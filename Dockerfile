# Build inside the image, so a fresh clone needs no local Java or Gradle run
FROM eclipse-temurin:17-jdk AS build
WORKDIR /src
COPY gradlew settings.gradle build.gradle ./
COPY gradle gradle
COPY src/main src/main
# bootJar writes only the runnable jar, never the "-plain" one
RUN sh ./gradlew --no-daemon bootJar

FROM eclipse-temurin:17-jre
COPY --from=build /src/build/libs/*.jar /app.jar
ENTRYPOINT ["java","-jar","/app.jar"]
