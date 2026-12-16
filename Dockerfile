# One Dockerfile for both services: docker build --build-arg SERVICE=order-service -t order-service .
FROM maven:3.9-eclipse-temurin-21 AS build
ARG SERVICE
WORKDIR /src
COPY pom.xml .
COPY inventory-service/pom.xml inventory-service/
COPY order-service/pom.xml order-service/
RUN mvn -B -q -pl ${SERVICE} -am dependency:go-offline
COPY . .
RUN mvn -B -q -pl ${SERVICE} -am package -DskipTests && cp ${SERVICE}/target/${SERVICE}-*.jar /app.jar

FROM eclipse-temurin:21-jre
RUN useradd --system --uid 1001 app
COPY --from=build /app.jar /app/app.jar
USER 1001
EXPOSE 8080
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/app.jar"]
