FROM maven:3.9.9-eclipse-temurin-21 AS build
WORKDIR /workspace
COPY pom.xml .
COPY config ./config
COPY src ./src
RUN mvn -B -DskipTests package

FROM eclipse-temurin:21-jre-jammy
RUN useradd --uid 10001 --create-home --shell /bin/false gateway
WORKDIR /app
COPY --from=build /workspace/target/llm-gateway.jar /app/llm-gateway.jar
USER gateway
EXPOSE 8081
ENTRYPOINT ["java", "-jar", "/app/llm-gateway.jar"]
