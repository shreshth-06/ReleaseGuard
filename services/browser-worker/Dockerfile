FROM eclipse-temurin:21-jdk-noble@sha256:a14f6874e06bff96fbb3eba067a30fdb3581cf6ec59e1666b0e32b8635242138 AS build
WORKDIR /workspace/services/browser-worker
COPY services/browser-worker/.mvn .mvn
COPY services/browser-worker/mvnw services/browser-worker/pom.xml ./
RUN --mount=type=cache,target=/root/.m2,sharing=locked ./mvnw -q -B dependency:go-offline
COPY contracts /workspace/contracts
COPY services/browser-worker/src src
RUN --mount=type=cache,target=/root/.m2,sharing=locked ./mvnw -q -B package -DskipTests \
 && ./mvnw -q -B dependency:copy-dependencies -DoutputDirectory=target/deps \
 && mkdir /driver && cd /driver \
 && for j in /workspace/services/browser-worker/target/deps/driver-*.jar; do jar xf "$j"; done \
 && case "$(uname -m)" in aarch64) d=linux-arm64;; *) d=linux;; esac && mv "driver/$d" /playwright-driver \
 && mv driver/package /playwright-driver/package && chmod +x /playwright-driver/node

FROM mcr.microsoft.com/playwright:v1.66.1-noble@sha256:6e51ecafc37cbc4a35e851b5610767561f89e7f0de7d2e91032b74a24f854199 AS runtime
COPY --from=eclipse-temurin:21-jre-noble@sha256:db4cf61361c5cea7f09b6bbfecfc909f5be488e00f8fb03a17c4426df1e05a25 /opt/java/openjdk /opt/java/openjdk
COPY --from=build /playwright-driver /opt/playwright-driver
ENV PATH=/opt/java/openjdk/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD=1 HOME=/tmp
RUN useradd --system --uid 10001 --no-create-home releaseguard
WORKDIR /app

FROM runtime AS browser-test
COPY --from=build /workspace/services/browser-worker/target /app/target
COPY contracts /app/contracts
USER 10001
ENTRYPOINT ["java","-Dplaywright.cli.dir=/opt/playwright-driver","-cp","target/test-classes:target/classes:target/deps/*","org.junit.platform.console.ConsoleLauncher","execute","--scan-classpath=target/test-classes","--include-tag=browser","--details=tree","--disable-banner","--disable-ansi-colors"]

FROM runtime
COPY --from=build /workspace/services/browser-worker/target/browser-worker-0.1.0.jar app.jar
USER 10001
ENTRYPOINT ["java","-XX:MaxRAMPercentage=25","-Dplaywright.cli.dir=/opt/playwright-driver","-jar","app.jar"]
