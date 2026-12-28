FROM gradle:8.9-jdk21 AS build
USER root
RUN mkdir -p /workspace && chown gradle:gradle /workspace
WORKDIR /workspace
COPY --chown=gradle:gradle build.gradle settings.gradle ./
COPY --chown=gradle:gradle src/ ./src/
USER gradle
RUN sed -i "s|repositories {mavenCentral()}|repositories { maven { url = uri('https://maven-central.storage-download.googleapis.com/maven2/') }; mavenCentral() }|" build.gradle
RUN test -f src/main/java/social/Server.java || (echo "Missing src/main/java/social/Server.java. Check repository folders."; exit 1)
RUN gradle --no-daemon --max-workers=1 --console=plain --stacktrace installDist

FROM eclipse-temurin:21-jre
RUN apt-get update && apt-get install -y --no-install-recommends ffmpeg && apt-get clean
COPY --from=build /workspace/build/install/social /srv
ENTRYPOINT ["/srv/bin/social"]
