FROM node:24.22.2-bookworm-slim@sha256:01d566e8d94d8c619591d78652babfccd3c6992a3dffa9ed5ab39e11cf6c70e9 AS js-parser

WORKDIR /opt/livingdocs/s03-js
COPY backend/source-intelligence-service/src/main/js/package.json backend/source-intelligence-service/src/main/js/package-lock.json ./
RUN npm ci --omit=dev --ignore-scripts --no-audit --no-fund
COPY backend/source-intelligence-service/src/main/js/project-source.mjs ./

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
COPY --from=js-parser /usr/local/bin/node /opt/livingdocs/bin/node
COPY --from=js-parser /opt/livingdocs/s03-js /opt/livingdocs/s03-js

USER 10001

RUN /opt/livingdocs/bin/node --version

EXPOSE 8080

ENTRYPOINT ["java", "-jar", "app.jar"]
