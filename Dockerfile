FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /build
COPY pom.xml .
COPY src ./src
RUN mvn -B -DskipTests package -Dmain.class=web.WebServer

FROM eclipse-temurin:21-jre
RUN groupadd --system --gid 10001 simplxdms \
    && useradd --system --uid 10001 --gid simplxdms --home-dir /app --no-create-home simplxdms \
    && mkdir -p /app /data \
    && chown simplxdms:simplxdms /data
COPY --from=build /build/target/SimplxDMS-1.0-SNAPSHOT.jar /app/simplxdms.jar
USER simplxdms
WORKDIR /app
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/simplxdms.jar"]
