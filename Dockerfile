FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /build
COPY pom.xml ./
COPY src ./src
RUN --mount=type=cache,target=/root/.m2 mvn -B -DskipTests package

FROM eclipse-temurin:21-jre-alpine
RUN addgroup -g 10001 harbor && adduser -D -u 10001 -G harbor harbor && mkdir -p /data/objects && chown -R harbor:harbor /data
WORKDIR /app
COPY --from=build /build/target/doc-harbor-1.0.0-SNAPSHOT.jar /app/app.jar
USER 10001:10001
ENV OBJECTS_PATH=/data/objects
EXPOSE 8088
ENTRYPOINT ["java","-XX:MaxRAMPercentage=70","-jar","/app/app.jar"]
