FROM maven:3.9-eclipse-temurin-21 AS build

WORKDIR /build/backend/source-intelligence-service

COPY backend/source-intelligence-service/pom.xml backend/source-intelligence-service/mvnw ./
COPY backend/source-intelligence-service/.mvn ./.mvn
COPY backend/source-intelligence-service/src ./src
COPY contracts/events/repository-source-event.v1.schema.json /build/contracts/events/
COPY contracts/events/document-published.v1.schema.json /build/contracts/events/
RUN ./mvnw -B -ntp -DskipTests package

FROM eclipse-temurin:21-jre

WORKDIR /app

COPY --from=build /build/backend/source-intelligence-service/target/*.jar app.jar

USER 10001

EXPOSE 8080

ENTRYPOINT ["java", "-jar", "app.jar"]
