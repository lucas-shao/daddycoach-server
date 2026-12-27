# syntax=docker/dockerfile:1

FROM maven:3.9.9-eclipse-temurin-21 AS build
WORKDIR /src
ENV MAVEN_OPTS="-Xmx512m"
COPY pom.xml .
COPY .mvn .mvn
COPY mvnw .
RUN chmod +x mvnw && ./mvnw -B -q -DskipTests dependency:go-offline
COPY src src
RUN ./mvnw -B -DskipTests package

FROM eclipse-temurin:21-jre-jammy
ARG APP_GIT_SHA=unknown
ARG APP_BUILD_TIME=unknown
LABEL org.opencontainers.image.title="daddycoach-server" \
      org.opencontainers.image.revision="${APP_GIT_SHA}" \
      org.opencontainers.image.created="${APP_BUILD_TIME}" \
      me.daddycoach.git-sha="${APP_GIT_SHA}"
RUN apt-get update \
    && apt-get install -y --no-install-recommends wget ffmpeg webp \
    && rm -rf /var/lib/apt/lists/* \
    && useradd --system --uid 10001 --create-home --home-dir /app daddycoach \
    && mkdir -p /var/lib/daddycoach/media \
    && chown -R daddycoach:daddycoach /app /var/lib/daddycoach
WORKDIR /app
COPY --from=build /src/target/daddycoach-server-0.1.0-SNAPSHOT.jar /app/app.jar
USER daddycoach
ENV JAVA_OPTS="-Xms128m -Xmx384m -XX:MaxMetaspaceSize=160m -XX:+UseSerialGC -XX:ActiveProcessorCount=2" \
    JAVA_TOOL_OPTIONS="-Xms128m -Xmx384m -XX:MaxMetaspaceSize=160m -XX:+UseSerialGC -XX:ActiveProcessorCount=2" \
    APP_GIT_SHA="${APP_GIT_SHA}" \
    TZ=Asia/Shanghai
EXPOSE 8080
ENTRYPOINT ["sh", "-c", "java $JAVA_OPTS -jar /app/app.jar"]
