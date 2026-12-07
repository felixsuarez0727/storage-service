FROM maven:3.9.9-eclipse-temurin-21-alpine AS build
WORKDIR /workspace
COPY pom.xml .
RUN mvn -B dependency:go-offline
COPY src ./src
RUN mvn -B package -DskipTests

FROM eclipse-temurin:21-jre-alpine
WORKDIR /app
RUN addgroup -S spring && adduser -S spring -G spring \
    && mkdir -p /var/lib/storage && chown spring:spring /var/lib/storage
COPY --from=build /workspace/target/storage-service-0.0.1-SNAPSHOT.jar /app/app.jar
ENV STORAGE_DIRECTORY=/var/lib/storage
EXPOSE 8080
USER spring
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75.0", "-jar", "/app/app.jar"]
