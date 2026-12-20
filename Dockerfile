# Multi-stage production build with Java 21 and FFmpeg for HLS transcoding
FROM eclipse-temurin:21-jdk-jammy AS builder
WORKDIR /workspace

COPY mvnw pom.xml ./
COPY .mvn .mvn
RUN chmod +x mvnw && ./mvnw dependency:go-offline -B

COPY src src
RUN ./mvnw clean package -DskipTests -B

FROM eclipse-temurin:21-jre-jammy AS runtime
RUN apt-get update \
    && apt-get install -y --no-install-recommends ffmpeg \
    && rm -rf /var/lib/apt/lists/* \
    && groupadd --system lms \
    && useradd --system --gid lms --create-home lms

WORKDIR /app
COPY --from=builder /workspace/target/*.jar app.jar
RUN chown -R lms:lms /app

USER lms
EXPOSE 8080

ENTRYPOINT ["java", "-jar", "app.jar"]
