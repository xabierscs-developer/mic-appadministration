FROM maven:3.10.2-eclipse-temurin-27 AS build
WORKDIR /workspace
COPY pom.xml ./
RUN mvn -B -q dependency:go-offline
COPY src ./src
RUN mvn -B verify
# sqlite-jdbc extrae su libreria nativa a /tmp, que Docker monta noexec por defecto (tmpfs). Se deja ya extraida en la imagen
# (arquitectura del build) y se carga con -Dorg.sqlite.lib.path: no hace falta exec en /tmp.
RUN set -e; arch=$(uname -m); case "$arch" in x86_64) d=x86_64;; aarch64) d=aarch64;; *) echo "arquitectura no soportada: $arch"; exit 1;; esac; \
    mkdir -p /out /tmp/sqlite && cd /tmp/sqlite \
    && jar xf "$(find /root/.m2 -name 'sqlite-jdbc-*.jar' | head -1)" "org/sqlite/native/Linux/$d/libsqlitejdbc.so" \
    && cp "org/sqlite/native/Linux/$d/libsqlitejdbc.so" /out/libsqlitejdbc.so

# Imagen final: solo JRE. Sin docker CLI, sin docker.sock; toda operación sobre contenedores va al servicio executor por HTTP.
FROM eclipse-temurin:21-jre-noble
RUN apt-get update && apt-get -y upgrade && rm -rf /var/lib/apt/lists/*
RUN groupadd --system --gid 10001 appadmin \
    && useradd --system --uid 10001 --gid appadmin --no-create-home --shell /usr/sbin/nologin appadmin \
    && mkdir -p /var/lib/appadministration \
    && chown appadmin:appadmin /var/lib/appadministration
WORKDIR /app
COPY --from=build --chown=root:root /workspace/target/mic-appadministration-1.0.0.jar /app/application.jar
COPY --from=build --chown=root:root /out/libsqlitejdbc.so /opt/sqlite/libsqlitejdbc.so
ENV ADMIN_HOST=0.0.0.0 \
    ADMIN_PORT=8090 \
    ADMIN_MANAGEMENT_PORT=8092 \
    ADMIN_DATA_DIR=/var/lib/appadministration \
    EXECUTOR_URL=http://executor:8091 \
    JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=70 -XX:+ExitOnOutOfMemoryError -XX:+UseSerialGC -Xss512k -Djava.io.tmpdir=/tmp -Dorg.sqlite.tmpdir=/tmp -Dorg.sqlite.lib.path=/opt/sqlite -Dorg.sqlite.lib.name=libsqlitejdbc.so -Djava.security.egd=file:/dev/urandom"
USER appadmin:appadmin
VOLUME ["/var/lib/appadministration"]
EXPOSE 8090 8092
# Compatible con --read-only: solo escribe en /var/lib/appadministration (volumen) y /tmp (tmpfs; puede ser noexec, la libreria nativa de sqlite va en /opt/sqlite).
HEALTHCHECK --interval=10s --timeout=5s --start-period=45s --retries=6 \
    CMD ["bash", "-c", "exec 3<>/dev/tcp/127.0.0.1/${ADMIN_MANAGEMENT_PORT:-8092} && printf 'GET /actuator/health/readiness HTTP/1.0\\r\\nHost: localhost\\r\\n\\r\\n' >&3 && head -n 1 <&3 | grep -q ' 200'"]
STOPSIGNAL SIGTERM
ENTRYPOINT ["java", "-jar", "/app/application.jar"]
