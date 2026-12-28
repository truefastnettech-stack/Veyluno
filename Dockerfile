FROM gradle:8.9-jdk21 AS build
WORKDIR /home/gradle/project
COPY --chown=gradle:gradle . .
RUN gradle --no-daemon installDist
FROM eclipse-temurin:21-jre
RUN apt-get update && apt-get install -y --no-install-recommends ffmpeg
COPY --from=build /home/gradle/project/build/install/social /srv
ENTRYPOINT ["/srv/bin/social"]
