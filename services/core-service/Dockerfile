FROM eclipse-temurin:21-jdk-noble@sha256:a14f6874e06bff96fbb3eba067a30fdb3581cf6ec59e1666b0e32b8635242138 AS build
WORKDIR /workspace/services/core-service
COPY services/core-service/.mvn .mvn
COPY services/core-service/mvnw services/core-service/pom.xml ./
RUN --mount=type=cache,target=/root/.m2,sharing=locked ./mvnw -q -B dependency:go-offline
COPY contracts /workspace/contracts
COPY services/core-service/src src
RUN --mount=type=cache,target=/root/.m2,sharing=locked ./mvnw -q -B package -DskipTests

FROM eclipse-temurin:21-jre-noble@sha256:db4cf61361c5cea7f09b6bbfecfc909f5be488e00f8fb03a17c4426df1e05a25
RUN useradd --system --uid 10001 --no-create-home releaseguard
WORKDIR /app
COPY --from=build /workspace/services/core-service/target/core-service-0.1.0.jar app.jar
USER 10001
ENTRYPOINT ["java","-XX:MaxRAMPercentage=70","-Dsun.net.inetaddr.ttl=10","-jar","app.jar"]
