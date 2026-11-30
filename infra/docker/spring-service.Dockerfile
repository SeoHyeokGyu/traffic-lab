# 모든 Spring 서비스가 공유한다. 빌드 컨텍스트는 저장소 루트다.
#   docker build -f infra/docker/spring-service.Dockerfile --build-arg MODULE=platform/gateway .
# MODULE 은 모듈 디렉터리 경로다. 멀티 아키텍처(amd64, arm64) 베이스 이미지를 쓴다.

FROM eclipse-temurin:25-jdk AS build
ARG MODULE
WORKDIR /src
COPY gradlew settings.gradle.kts build.gradle.kts ./
COPY gradle gradle
COPY buildSrc buildSrc
COPY platform platform
COPY scenarios scenarios
RUN --mount=type=cache,target=/root/.gradle \
    ./gradlew --no-daemon ":$(echo "${MODULE}" | tr / :):bootJar" \
    && cp "${MODULE}/build/libs/app.jar" /app.jar

FROM eclipse-temurin:25-jre
RUN apt-get update \
    && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/* \
    && useradd --system --no-create-home app
USER app
WORKDIR /app
COPY --from=build /app.jar app.jar
ENV JAVA_OPTS="-XX:MaxRAMPercentage=70"
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar app.jar"]
