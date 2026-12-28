package com.eventrelay.gateway;

import org.springframework.cloud.gateway.route.RouteLocator;
import org.springframework.cloud.gateway.route.builder.RouteLocatorBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
class Routes {
    @Bean
    RouteLocator relayRoutes(RouteLocatorBuilder builder) {
        return builder.routes()
                .route("endpoints", r -> r.path("/api/endpoints", "/api/endpoints/**").uri("http://endpoints:8080"))
                .route("events", r -> r.path("/api/events", "/api/events/**").uri("http://ingestion:8080"))
                .route("analytics", r -> r.path("/api/attempts", "/api/summary").uri("http://analytics:8080"))
                .route("live", r -> r.path("/api/live").uri("ws://notifications:8080"))
                .build();
    }
}
