FROM eclipse-temurin:21-jdk-alpine AS build
WORKDIR /workspace

# 의존성은 소스보다 드물게 바뀌므로 먼저 받아 두고 다음 빌드에서 재사용한다
COPY gradlew settings.gradle build.gradle ./
COPY gradle gradle
RUN ./gradlew dependencies --no-daemon -q > /dev/null

COPY src src
RUN ./gradlew bootJar --no-daemon -q \
    && cp build/libs/*.jar app.jar \
    && java -Djarmode=tools -jar app.jar extract --layers --destination extracted

FROM eclipse-temurin:21-jre-alpine
WORKDIR /app
RUN addgroup -S app && adduser -S app -G app

# 자주 바뀌는 순서의 반대로 복사해, 소스만 바뀌면 마지막 층만 새로 만든다
COPY --from=build /workspace/extracted/dependencies/ ./
COPY --from=build /workspace/extracted/spring-boot-loader/ ./
COPY --from=build /workspace/extracted/snapshot-dependencies/ ./
COPY --from=build /workspace/extracted/application/ ./

USER app
EXPOSE 8080

# 힙은 컨테이너 메모리에 맞춘다. 실행할 때 같은 환경 변수로 바꿀 수 있다
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75"

HEALTHCHECK --interval=10s --timeout=3s --start-period=60s --retries=3 \
    CMD wget -qO /dev/null "http://localhost:${MANAGEMENT_SERVER_PORT:-8080}/actuator/health" || exit 1

ENTRYPOINT ["java", "-jar", "app.jar"]
