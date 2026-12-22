# Optional: only if you prefer Docker to the systemd way in README.md.
# First run ./gradlew :server:installDist, then build from the project folder:
#   docker build -f deploy/Dockerfile -t vancsplora-server server/build/install
FROM eclipse-temurin:21-jre-alpine
RUN addgroup -S -g 10001 vancsplora && adduser -S -D -H -u 10001 -G vancsplora -s /sbin/nologin vancsplora \
    && mkdir /data && chown vancsplora:vancsplora /data && chmod 700 /data
COPY --chown=root:root server/ /app/
USER 10001:10001
ENV DATA_DIR=/data \
    JAVA_OPTS="-Xms32m -Xmx160m -XX:+UseSerialGC -XX:MaxMetaspaceSize=96m -XX:ReservedCodeCacheSize=48m -Xss512k -XX:+ExitOnOutOfMemoryError"
VOLUME /data
ENTRYPOINT ["sh", "/app/bin/server"]
