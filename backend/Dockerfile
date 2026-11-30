# 백엔드 배포 이미지 (apps/mobile/deploy/compose.yaml 의 backend 서비스가 이 파일로 빌드)
# 1단계: Gradle 로 실행 jar 생성   2단계: JRE 만 있는 작은 이미지에서 jar 실행
# 비밀값(DB 비밀번호, JWT_SECRET 등)은 이미지에 넣지 않음 → 실행할 때 backend.env 로 주입

FROM eclipse-temurin:21-jdk AS build
WORKDIR /src
# Gradle 설정만 먼저 복사 → 소스만 바뀌면 의존성 내려받기 단계는 캐시를 다시 씀
COPY gradlew settings.gradle build.gradle ./
COPY gradle gradle
RUN sh ./gradlew --no-daemon -q dependencies > /dev/null
COPY src src
# 테스트는 CI(Backend CI)에서 돌리므로 이미지 빌드에서는 jar 만 만듦
RUN sh ./gradlew --no-daemon -q bootJar && cp build/libs/eodiisseo.jar /app.jar

FROM eclipse-temurin:21-jre
# root 가 아닌 사용자로 실행
RUN useradd --system --uid 10001 app
USER app
COPY --from=build /app.jar /app/app.jar
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar", "--server.port=8080"]
