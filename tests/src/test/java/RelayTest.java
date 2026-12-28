import io.restassured.RestAssured;
import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashSet;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.stream.IntStream;
import org.junit.jupiter.api.*;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;

class RelayTest {
    static String key;

    @BeforeAll static void setup() throws Exception {
        RestAssured.baseURI = "http://127.0.0.1:8280/api";
        var props = new Properties();
        try (var file = Files.newInputStream(Path.of("../.env"))) { props.load(file); }
        key = props.getProperty("RELAY_API_KEY");
    }

    RequestSpecification api() {
        return given().header("Authorization", "Bearer " + key).contentType("application/json");
    }

    String endpoint(String target) {
        return api().body("""
                {"name":"Integration %s","url":"http://receiver:8080/%s"}
                """.formatted(target, target)).post("/endpoints").then().statusCode(201)
                .body("signingSecret", matchesPattern("[0-9a-f]{64}")).extract().path("endpoint.id");
    }

    Response submit(String endpoint, String request, int amount) {
        return api().header("Idempotency-Key", request).body("""
                {"endpointId":"%s","type":"payment.created","data":{"amount":%d}}
                """.formatted(endpoint, amount)).post("/events");
    }

    void awaitHistory(String id, String expected, int attempts) {
        assertTimeoutPreemptively(Duration.ofSeconds(65), () -> {
            while (true) {
                var event = api().get("/events/" + id).then().statusCode(200).extract().jsonPath();
                var rows = api().queryParam("eventId", id).get("/attempts").then().statusCode(200).extract().jsonPath();
                if (expected.equals(event.getString("status")) && attempts == rows.getList("$").size()) {
                    assertEquals(attempts, event.getInt("attempts"));
                    assertEquals(expected, rows.getString("[0].status"));
                    return;
                }
                Thread.sleep(500);
            }
        });
    }

    @Test void credentialsAndValidation() {
        given().get("/events").then().statusCode(401);
        api().body("{\"name\":\"Unsafe\",\"url\":\"http://localhost:3306\"}")
                .post("/endpoints").then().statusCode(400);
        api().body("{}").post("/events").then().statusCode(400);
        api().get("/endpoints").then().statusCode(200).body(not(containsString("signingSecret")));
        api().get("/summary").then().statusCode(200);
    }

    @Test void singleEventAcrossConcurrentSubmissions() throws Exception {
        String endpoint = endpoint("ok");
        String request = UUID.randomUUID().toString();
        var ids = new HashSet<String>();
        try (var pool = Executors.newFixedThreadPool(8)) {
            var calls = IntStream.range(0, 8).mapToObj(n -> pool.submit(() ->
                    submit(endpoint, request, 42).then().statusCode(202).extract().<String>path("id"))).toList();
            for (var call : calls) ids.add(call.get(30, TimeUnit.SECONDS));
        }
        assertEquals(1, ids.size());
        submit(endpoint, request, 43).then().statusCode(409);
        String id = ids.iterator().next();
        awaitHistory(id, "DELIVERED", 1);
        api().body("{}").post("/events/" + id + "/replay").then().statusCode(409);
        api().body("{\"enabled\":false}").patch("/endpoints/" + endpoint).then().statusCode(204);
        submit(endpoint, request, 42).then().statusCode(202).body("id", equalTo(id));
        submit(endpoint, UUID.randomUUID().toString(), 99).then().statusCode(409);
    }

    @Test void transientFailureRetriesThenSucceeds() {
        String id = submit(endpoint("retry"), UUID.randomUUID().toString(), 1)
                .then().statusCode(202).extract().path("id");
        awaitHistory(id, "DELIVERED", 2);
        api().queryParam("eventId", id).get("/attempts").then().body("httpCode", contains(204, 503));
    }

    @Test void permanentFailureCanBeReplayed() {
        String id = submit(endpoint("reject"), UUID.randomUUID().toString(), 1)
                .then().statusCode(202).extract().path("id");
        awaitHistory(id, "DEAD", 1);
        api().body("{}").post("/events/" + id + "/replay").then().statusCode(202);
        awaitHistory(id, "DEAD", 2);
    }
}
