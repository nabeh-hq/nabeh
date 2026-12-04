# syntax=docker/dockerfile:1

# Extract Spring Boot layers on the build host architecture (platform-independent
# bytecode) so multi-arch builds (amd64 + arm64) avoid running JVM extraction
# under emulation and maximize Docker layer caching across releases.
FROM --platform=$BUILDPLATFORM eclipse-temurin:27-jdk AS extract
WORKDIR /extract

ARG JAR_FILE=nabeh-server/target/nabeh-server-*.jar
COPY ${JAR_FILE} app.jar

RUN java -Djarmode=tools -jar app.jar extract --layers --application-filename app.jar --destination extracted

# Build a minimal target-platform JRE 27 via jlink. Independent of app.jar so
# this layer stays cached across application rebuilds. Omits unused JDK modules
# and the default CDS archives (replaced by the Project Leyden AOT cache below).
FROM eclipse-temurin:27-jdk AS jre-build

RUN jlink \
    --add-modules java.base,java.compiler,java.desktop,java.instrument,java.logging,java.management,java.naming,java.net.http,java.scripting,java.security.jgss,java.security.sasl,java.sql,java.sql.rowset,java.transaction.xa,java.xml,java.xml.crypto,jdk.charsets,jdk.crypto.cryptoki,jdk.crypto.ec,jdk.httpserver,jdk.jfr,jdk.localedata,jdk.management,jdk.management.agent,jdk.management.jfr,jdk.naming.dns,jdk.net,jdk.nio.mapmode,jdk.security.auth,jdk.security.jgss,jdk.unsupported,jdk.xml.dom,jdk.zipfs \
    --strip-debug \
    --no-man-pages \
    --no-header-files \
    --compress=zip-6 \
    --output /opt/jre

# Project Leyden AOT cache training run (JEP 483 / 514 / 515 / 516).
# Must run on the exact same OS, architecture, and custom jlink JRE as runtime
# because the .aot archive binds to the module graph and JVM binary. Train with
# -cp /app/app.jar (without /app/drivers/*) so the classpath prefix matches both
# when /app/drivers is empty and when extra JDBC drivers are mounted at runtime.
FROM debian:trixie-slim AS aot

ENV LANG=C.UTF-8 \
    JAVA_HOME=/opt/java/openjdk \
    PATH="/opt/java/openjdk/bin:${PATH}"

WORKDIR /app

COPY --from=jre-build /opt/jre /opt/java/openjdk
COPY --from=extract /extract/extracted/dependencies/ ./
COPY --from=extract /extract/extracted/spring-boot-loader/ ./
COPY --from=extract /extract/extracted/snapshot-dependencies/ ./
COPY --from=extract /extract/extracted/application/ ./

RUN java -XX:AOTCacheOutput=/app/app.aot \
         -Dspring.context.exit=onRefresh \
         -Dnabeh.web.enabled=false \
         -Dnabeh.schema-linking.enabled=false \
         -Dnabeh.report.enabled=false \
         -Dspring.autoconfigure.exclude=org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration \
         -cp /app/app.jar \
         io.github.nabehhq.nabeh.server.NabehServerApplication

FROM debian:trixie-slim AS runtime

LABEL org.opencontainers.image.title="Nabeh Server" \
      org.opencontainers.image.description="Self-hosted AI data insights and reporting platform with guarded Text-to-SQL, semantic layer, async/scheduled reports, and MCP tools" \
      org.opencontainers.image.url="https://github.com/nabeh-hq/nabeh" \
      org.opencontainers.image.source="https://github.com/nabeh-hq/nabeh" \
      org.opencontainers.image.documentation="https://github.com/nabeh-hq/nabeh#readme" \
      org.opencontainers.image.vendor="Nabeh" \
      org.opencontainers.image.licenses="Apache-2.0"

ENV LANG=C.UTF-8 \
    JAVA_HOME=/opt/java/openjdk \
    PATH="/opt/java/openjdk/bin:${PATH}"

# Apache POI (SXSSFWorkbook) requires fontconfig and a fallback font for sheet text
# metrics. Dedicated non-root user (numeric UID/GID for Kubernetes runAsNonRoot
# compatibility): custom JRE, application JARs, and the AOT cache stay root-owned
# (read-only); only writable runtime directories are owned by the nabeh user.
# Mount extra JDBC drivers into /app/drivers at runtime.
RUN apt-get update \
    && apt-get install -y --no-install-recommends fontconfig fonts-dejavu-core \
    && rm -rf /var/lib/apt/lists/* \
    && groupadd --gid 10001 nabeh \
    && useradd --uid 10001 --gid nabeh --no-create-home --no-log-init --home-dir /app --shell /usr/sbin/nologin nabeh \
    && mkdir -p /app/drivers /app/data/reports /var/lib/nabeh/reports \
    && chown -R nabeh:nabeh /app/data /var/lib/nabeh

WORKDIR /app

# Copy from least to most frequently changing to maximize Docker layer caching.
COPY --from=jre-build /opt/jre /opt/java/openjdk
COPY --from=extract /extract/extracted/dependencies/ ./
COPY --from=extract /extract/extracted/spring-boot-loader/ ./
COPY --from=extract /extract/extracted/snapshot-dependencies/ ./
COPY --from=extract /extract/extracted/application/ ./
COPY --from=aot /app/app.aot ./app.aot

USER 10001:10001

EXPOSE 8080
ENV JAVA_OPTS=""

HEALTHCHECK --interval=30s --timeout=5s --start-period=30s --retries=3 \
    CMD ["/bin/bash", "-c", "exec 3<>/dev/tcp/127.0.0.1/${SERVER_PORT:-8080} && printf 'GET /actuator/health/readiness HTTP/1.1\\r\\nHost: localhost\\r\\nConnection: close\\r\\n\\r\\n' >&3 && head -n 1 <&3 | grep -q '200'"]

# Use exec so the JVM is PID 1 and receives SIGTERM cleanly for graceful shutdown.
# -XX:AOTCache precedes $JAVA_OPTS so operators keep the Project Leyden AOT cache
# when setting heap/GC options in JAVA_OPTS, while still being able to disable or
# override it (e.g. JAVA_OPTS="-XX:AOTMode=off"). Single quotes prevent shell glob
# expansion of /app/drivers/*; Java expands the classpath wildcard safely whether
# /app/drivers is empty or contains mounted JARs.
ENTRYPOINT ["sh", "-c", "exec java -XX:AOTCache=/app/app.aot $JAVA_OPTS -cp '/app/app.jar:/app/drivers/*' io.github.nabehhq.nabeh.server.NabehServerApplication \"$@\"", "--"]
