FROM maven:3.9.9-eclipse-temurin-17 AS build

WORKDIR /build

COPY pom.xml ./
RUN mvn -B -ntp -DskipTests dependency:go-offline

COPY src ./src
RUN mvn -B -ntp -DskipTests package

FROM eclipse-temurin:17-jre-noble

RUN apt-get update \
    && apt-get install -y --no-install-recommends curl netcat-openbsd \
    && rm -rf /var/lib/apt/lists/* \
    && groupadd --system xiaocan \
    && useradd --system --gid xiaocan --home-dir /app --shell /usr/sbin/nologin xiaocan \
    && mkdir -p /app/logs \
    && chown -R xiaocan:xiaocan /app

WORKDIR /app

COPY --from=build --chown=xiaocan:xiaocan /build/target/xiaocan.jar /app/xiaocan.jar
COPY --chown=xiaocan:xiaocan docker-entrypoint.sh /app/docker-entrypoint.sh
RUN chmod 0755 /app/docker-entrypoint.sh

USER xiaocan

EXPOSE 10234

ENTRYPOINT ["/app/docker-entrypoint.sh"]
