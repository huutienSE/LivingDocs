FROM maven:3.9-eclipse-temurin-21 AS build

WORKDIR /build/backend/document-governance-service

COPY backend/document-governance-service/pom.xml .
COPY backend/document-governance-service/src ./src
COPY contracts/events/document-published.v1.schema.json /build/contracts/events/

RUN mvn -B -ntp -DskipTests package

FROM eclipse-temurin:21-jre

WORKDIR /app

COPY --from=build /build/backend/document-governance-service/target/*.jar app.jar

USER 10001

EXPOSE 8080

ENTRYPOINT ["java", "-jar", "app.jar"]