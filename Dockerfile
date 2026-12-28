FROM eclipse-temurin:21-jre-alpine
ARG SERVICE
WORKDIR /app
COPY backend/${SERVICE}/target/${SERVICE}.jar app.jar
USER 10001:10001
ENV JAVA_TOOL_OPTIONS="-Xms32m -Xmx112m -XX:ActiveProcessorCount=2 -XX:+UseSerialGC -XX:TieredStopAtLevel=1 -Xss512k -XX:+ExitOnOutOfMemoryError"
ENTRYPOINT ["java","-jar","app.jar"]
