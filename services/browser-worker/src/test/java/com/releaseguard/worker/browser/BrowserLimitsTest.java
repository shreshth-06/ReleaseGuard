package com.releaseguard.worker.browser;

import static org.assertj.core.api.Assertions.assertThat;

import com.releaseguard.worker.messaging.EventContracts;
import com.releaseguard.worker.tasks.WorkerTasks;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Tag("browser")
class BrowserLimitsTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String SHOP = "http://shop.test:3001";
    private static final List<String> LEAKS = new CopyOnWriteArrayList<>();
    private static final List<String> VISITS = new CopyOnWriteArrayList<>();
    private static final EventContracts CONTRACTS = new EventContracts();
    private static String ip;
    private static HttpServer shop;
    private static HttpServer evil;

    @BeforeAll
    static void servers() throws Exception {
        ip = NetworkInterface.networkInterfaces().flatMap(NetworkInterface::inetAddresses)
                .filter(a -> a instanceof Inet4Address && !a.isLoopbackAddress()).findFirst().orElseThrow().getHostAddress();
        shop = serve(3001, BrowserLimitsTest::shop);
        evil = serve(3002, x -> {
            LEAKS.add(x.getRequestURI().toString());
            page(x, 200, "text/html", "<h1>Evil</h1>");
        });
    }

    private interface Handler {
        void handle(HttpExchange exchange) throws Exception;
    }

    private static HttpServer serve(int port, Handler handler) throws Exception {
        var server = HttpServer.create(new InetSocketAddress("0.0.0.0", port), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext("/", x -> {
            try (x) {
                handler.handle(x);
            } catch (Exception e) {
                // Shreshth :: The browser went away, which several tests intend.
            }
        });
        server.start();
        return server;
    }

    @AfterAll
    static void stop() {
        shop.stop(0);
        evil.stop(0);
    }

    @BeforeEach
    void clear() {
        LEAKS.clear();
        VISITS.clear();
    }

    @AfterEach
    void nothingEscapedOrStayed() {
        assertThat(LEAKS).as("requests that reached the other server").isEmpty();
        assertThat(ProcessHandle.current().descendants().filter(ProcessHandle::isAlive)
                .filter(p -> !zombie(p.pid())).map(p -> p.info().command().orElse("?")).toList()).as("browser processes left").isEmpty();
    }

    private static boolean zombie(long pid) {
        try {
            return Files.readString(Path.of("/proc/" + pid + "/stat")).matches("(?s).*\\) Z .*");
        } catch (Exception e) {
            return true;
        }
    }

    private static void page(HttpExchange x, int status, String type, String body) throws Exception {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        x.getResponseHeaders().set("Content-Type", type);
        x.sendResponseHeaders(status, bytes.length);
        x.getResponseBody().write(bytes);
    }

    private static void redirect(HttpExchange x, String to) throws Exception {
        x.getResponseHeaders().set("Location", to);
        x.sendResponseHeaders(302, -1);
    }

    private static void shop(HttpExchange x) throws Exception {
        String path = x.getRequestURI().getPath();
        VISITS.add(path);
        String evilIp = "http://" + ip + ":3002";
        switch (path) {
            case "/health" -> page(x, 200, "application/json", "{\"status\":\"UP\",\"build\":\"1.0.0+BUG-03\"}");
            case "/to-ip" -> redirect(x, evilIp + "/r1");
            case "/to-name" -> redirect(x, "http://evil.test:3002/r2");
            case "/to-port" -> redirect(x, "http://shop.test:3002/r3");
            case "/to-loopback" -> redirect(x, "http://127.0.0.1:3002/r4");
            case "/to-own-ip" -> redirect(x, "http://" + ip + ":3001/ok");
            case "/to-metadata" -> redirect(x, "http://169.254.169.254/latest/meta-data/");
            case "/to-file" -> redirect(x, "file:///etc/passwd");
            case "/two-hops" -> redirect(x, "/to-port");
            case "/to-health" -> redirect(x, "/health");
            case "/to-admin" -> redirect(x, "/admin");
            case "/loop" -> redirect(x, "/loop");
            case "/moved" -> redirect(x, "/ok");
            case "/script-redirect" -> page(x, 200, "text/html", "<h1>Hi</h1><script>location='" + evilIp + "/s1'</script>");
            case "/script-health" -> page(x, 200, "text/html", "<h1>Hi</h1><script>history.replaceState(0,'','/health')</script>");
            case "/hostile" -> page(x, 200, "text/html", """
                    <h1>Hostile</h1><img src="EVIL/img"><link rel=stylesheet href="EVIL/css"><iframe src="EVIL/frame"></iframe>
                    <link rel=preconnect href="EVIL"><link rel=dns-prefetch href="//evil.test"><meta http-equiv=refresh content="1;url=EVIL/meta">
                    <iframe src="/health"></iframe><a id=d href="/file" download>Save</a><form id=f action="EVIL/form" method=post target=x></form>
                    <script>
                    const t = (f) => { try { const p = f(); if (p && p.catch) p.catch(() => 0); } catch (e) {} };
                    t(() => fetch('EVIL/fetch', {mode: 'no-cors'})); t(() => fetch('http://localhost:3002/fetch2', {mode: 'no-cors'}));
                    t(() => new WebSocket('ws://HOST:3002/ws')); t(() => new EventSource('EVIL/sse'));
                    t(() => navigator.sendBeacon('EVIL/beacon', 'x')); t(() => window.open('EVIL/popup')); t(() => window.open('/ok'));
                    t(() => document.getElementById('d').click()); t(() => document.getElementById('f').submit());
                    t(() => navigator.serviceWorker.register('/sw.js')); t(() => new Worker(URL.createObjectURL(new Blob(["fetch('EVIL/worker',{mode:'no-cors'})"]))));
                    t(() => { const r = new RTCPeerConnection({iceServers: [{urls: 'stun:HOST:3002'}]}); r.createDataChannel('x'); r.createOffer().then((o) => r.setLocalDescription(o)); });
                    alert('blocked?');
                    </script><button>Still here</button>""".replace("EVIL", evilIp).replace("HOST", ip));
            case "/file" -> {
                x.getResponseHeaders().set("Content-Disposition", "attachment; filename=x.bin");
                page(x, 200, "application/octet-stream", "x");
            }
            case "/endless" -> page(x, 200, "text/html", "<h1>Busy</h1><script>setTimeout(() => { while (true); }, 300)</script>");
            case "/silent" -> Thread.sleep(60_000);
            case "/broken" -> page(x, 500, "text/html", "<h1>Broken</h1>");
            case "/missing" -> page(x, 404, "text/html", "<h1>Missing</h1>");
            case "/json" -> page(x, 200, "application/json", "{\"defects\":[\"BUG-03\"]}");
            case "/many" -> page(x, 200, "text/html", "<p>First text</p>" + IntStream.range(0, 400)
                    .mapToObj(i -> "<span>Text " + i + "</span>").reduce("", String::concat) + "<button>Last</button>");
            case "/slow-data" -> {
                Thread.sleep(900);
                page(x, 200, "application/json", "{}");
            }
            case "/app" -> page(x, 200, "text/html", """
                    <button onclick="history.pushState(0,'','/cart'); document.body.innerHTML='<h1>Loading</h1>';
                    fetch('/slow-data').then(() => setTimeout(() => { document.body.innerHTML='<h1>Your cart</h1><button>Pay</button>'; }, 200))">Open cart</button>""");
            case "/polling" -> page(x, 200, "text/html", "<h1>Clock</h1><script>setInterval(() => fetch('/ok'), 100)</script>");
            case "/cookie" -> {
                String seen = x.getRequestHeaders().getFirst("Cookie");
                x.getResponseHeaders().set("Set-Cookie", "visited=yes");
                page(x, 200, "text/html", "<h1>Cookie " + (seen == null ? "none" : seen) + "</h1>");
            }
            case "/form" -> page(x, 200, "text/html", """
                    <h1>Sign in</h1><label for=e>Email address</label><input id=e type=email value="typed@private.example">
                    <label for=p>Password</label><input id=p type=password value="typed-password">
                    <input placeholder="Coupon"><textarea data-testid=note>typed note</textarea>
                    <button>Add</button><button>Add</button><button data-testid=go><svg></svg></button>
                    <select aria-label=Size><option>S<option>M</select><span data-testid=total>$90.00</span>
                    <p>Plain words</p><p style="display:none">Hidden words</p><button hidden>Hidden</button><div><i></i></div>
                    <button aria-label="Pay: &quot;now&quot;">Pay</button><input id=x><p>Signed in as qa@shop.test</p>
                    <span data-testid=who>qa@shop.test</span><a href="/health">Status</a>
                    <button onclick="if (e.value==='qa@shop.test' && p.value==='synthetic-Pass-123') { history.pushState(0,'','/account'); document.body.innerHTML='<h1>Welcome</h1><button>Sign out</button>'; }">Sign in</button>""");
            default -> page(x, 200, "text/html", "<h1>Shop " + path + "</h1><button>Buy</button>");
        }
    }

    private static WorkerTasks worker(Duration limit) {
        var guard = new TargetGuard(SHOP, "shop.test", host -> new InetAddress[] {InetAddress.getByName(ip)});
        return new WorkerTasks(guard, Map.of("RG_EMAIL", "qa@shop.test", "RG_PASS", "synthetic-Pass-123")::get, limit);
    }

    private static List<WorkerTasks.Part> discover(Duration limit, String journeys, String health, String... routes) {
        String json = """
                {"taskId":"00000000-0000-4000-8000-000000000015","type":"DISCOVERY","snapshotId":"00000000-0000-4000-8000-000000000009",
                 "environment":{"environmentId":"00000000-0000-4000-8000-000000000005","configurationVersion":1,"baseUrl":"%s",
                 "allowedRoutePrefixes":%s%s,"dataRefs":{"EMAIL":"env:RG_EMAIL","PASS":"env:RG_PASS","GONE":"env:RG_GONE"}},"journeys":%s}"""
                .formatted(SHOP, JSON.writeValueAsString(routes), health == null ? "" : ",\"healthCheckPath\":\"" + health + "\"", journeys);
        List<WorkerTasks.Part> parts = new ArrayList<>();
        worker(limit).run(JSON.readTree(json), parts::add);
        for (var part : parts) {
            assertThat(part.diagnosticCode()).as("problem before any page").isNull();
            if (part.route() != null) {
                assertThat(CONTRACTS.violations("json-schema/discovery-route.v1", JSON.writeValueAsString(part.route()))).isEmpty();
            }
        }
        return parts;
    }

    private static JsonNode only(String route) {
        return JSON.valueToTree(discover(Duration.ofSeconds(60), "[]", "/health", route).getFirst().route());
    }

    private static JsonNode journey(String steps, String... routes) {
        var parts = discover(Duration.ofSeconds(60), "[{\"stateKey\":\"signed-in\",\"steps\":" + steps + "}]", "/health", routes);
        return JSON.valueToTree(parts.getLast().route());
    }

    private static JsonNode element(JsonNode page, String field, String value) {
        return page.get("elements").valueStream().filter(e -> value.equals(e.path(field).asString(null))).findFirst().orElseThrow();
    }

    @Test
    void theOtherServerWouldNoticeAVisit() throws Exception {
        try (var http = java.net.http.HttpClient.newHttpClient()) {
            http.send(java.net.http.HttpRequest.newBuilder(java.net.URI.create("http://" + ip + ":3002/control")).build(),
                    java.net.http.HttpResponse.BodyHandlers.discarding());
        }
        assertThat(LEAKS).containsExactly("/control");
        LEAKS.clear();
    }

    @ParameterizedTest
    @ValueSource(strings = {"/to-ip", "/to-name", "/to-port", "/to-loopback", "/to-own-ip", "/to-metadata", "/to-file", "/two-hops",
            "/loop", "/to-health", "/to-admin"})
    void redirectsCannotLeaveTheApprovedPages(String route) {
        JsonNode page = only(route);
        assertThat(page.get("status").asString()).isEqualTo("FAILED");
        assertThat(page.get("errorCode").asString()).isIn("REDIRECT_BLOCKED", "BROWSER_FAILED");
        assertThat(page.get("elements")).isEmpty();
    }

    @Test
    void aMovedRouteIsReportedNotMislabelled() {
        var parts = discover(Duration.ofSeconds(60), "[]", "/health", "/moved", "/ok");
        assertThat(parts.get(0).route()).containsEntry("errorCode", "ROUTE_MOVED");
        assertThat(parts.get(1).succeeded()).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"/script-redirect", "/script-health"})
    void scriptsCannotMoveThePageEither(String route) {
        assertThat(only(route).get("elements").toString()).doesNotContain("Evil").doesNotContain("BUG-");
    }

    @Test
    void aHostilePageReachesNothing() {
        JsonNode page = only("/hostile");
        assertThat(page.get("status").asString()).isEqualTo("SUCCEEDED");
        assertThat(element(page, "accessibleName", "Still here").get("verification").asString()).isEqualTo("VERIFIED");
        assertThat(VISITS).doesNotContain("/sw.js", "/ok").filteredOn("/health"::equals).as("only our own check").hasSize(1);
    }

    @Test
    void theHealthPageIsNeverDiscovered() {
        assertThat(only("/health").get("errorCode").asString()).isEqualTo("PAGE_NOT_ALLOWED");
        var page = discover(Duration.ofSeconds(60), "[]", null, "/health", "/json");
        assertThat(page).allSatisfy(p -> assertThat(p.route()).containsEntry("errorCode", "NOT_A_PAGE"));
        JsonNode click = journey("""
                [{"stepKey":"S1","timeoutSeconds":5,"action":"NAVIGATE","relativePath":"/form"},
                 {"stepKey":"S2","timeoutSeconds":5,"action":"CLICK","locator":{"strategy":"ROLE","role":"link","value":"Status","exact":true}}]""", "/form");
        assertThat(click.get("status").asString()).isEqualTo("FAILED");
        assertThat(click.get("elements")).isEmpty();
    }

    @Test
    void aNameThatChangesItsAddressCannotMoveTheBrowser() {
        var lookups = new AtomicInteger();
        var guard = new TargetGuard(SHOP, "shop.test", host -> new InetAddress[] {
                InetAddress.getByName(lookups.getAndIncrement() == 0 ? ip : "127.0.0.1")});
        var target = guard.check(SHOP);
        try (var session = new BrowserSession(target, new PagePolicy(SHOP, List.of("/ok"), null), Duration.ofSeconds(30))) {
            for (int i = 0; i < 2; i++) {
                assertThat(new Discovery(session, new Secrets(Map.of(), n -> null)).route("/ok", 1000).failed()).isFalse();
            }
        }
        assertThat(lookups).hasValue(1);
    }

    @Test
    void aStuckPageIsEndedAndTheRestIsReported() {
        long start = System.nanoTime();
        var parts = discover(Duration.ofSeconds(8), "[]", "/health", "/endless", "/ok");
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(20));
        assertThat(parts).hasSize(2).allSatisfy(p -> assertThat(p.route()).containsEntry("errorCode", "TIME_LIMIT_REACHED"));
    }

    @Test
    void failuresHaveTheirOwnCodes() {
        var parts = discover(Duration.ofSeconds(60), "[]", "/health", "/broken", "/missing", "/silent", "/ok");
        assertThat(parts.stream().map(p -> p.route().get("errorCode"))).containsExactly("HTTP_500", "HTTP_404", "TIMEOUT", null);
        assertThat(parts).allSatisfy(p -> assertThat(p.buildLabel()).isEqualTo("1.0.0+BUG-03"));
    }

    @Test
    void theConnectionCheckReportsBuildAndProblems() {
        assertThat(check("/health").succeeded()).isTrue();
        assertThat(check("/health").buildLabel()).isEqualTo("1.0.0+BUG-03");
        assertThat(check("/broken").diagnosticCode()).isEqualTo("HTTP_500");
        assertThat(check("/to-port").diagnosticCode()).isEqualTo("REDIRECT_BLOCKED");
        var closed = new TargetGuard("http://shop.test:3999", "shop.test", h -> new InetAddress[] {InetAddress.getByName(ip)});
        List<WorkerTasks.Part> parts = new ArrayList<>();
        new WorkerTasks(closed, n -> null, Duration.ofSeconds(30)).run(checkTask("http://shop.test:3999", "/health"), parts::add);
        assertThat(parts.getFirst().diagnosticCode()).isEqualTo("CONNECTION_FAILED");
    }

    private static JsonNode checkTask(String origin, String health) {
        return JSON.readTree("{\"type\":\"CONNECTION_CHECK\",\"environment\":{\"baseUrl\":\"" + origin
                + "\",\"allowedRoutePrefixes\":[\"/ok\"],\"healthCheckPath\":\"" + health + "\"}}");
    }

    private static WorkerTasks.Part check(String health) {
        List<WorkerTasks.Part> parts = new ArrayList<>();
        worker(Duration.ofSeconds(30)).run(checkTask(SHOP, health), parts::add);
        assertThat(parts).hasSize(1);
        return parts.getFirst();
    }

    @Test
    void elementsAreCountedOnTheLivePage() {
        JsonNode page = only("/form");
        assertThat(element(page, "accessibleName", "Email address").toString()).contains("\"role\":\"textbox\"", "\"VERIFIED\"");
        assertThat(element(page, "accessibleName", "Password").at("/verification").asString()).isEqualTo("VERIFIED");
        assertThat(element(page, "accessibleName", "Add").toString()).contains("\"matchCount\":2", "\"AMBIGUOUS\"");
        assertThat(element(page, "testId", "go").at("/locator/strategy").asString()).isEqualTo("TEST_ID");
        assertThat(element(page, "testId", "total").toString()).contains("$90.00", "\"TEST_ID\"");
        assertThat(element(page, "text", "Plain words").at("/locator/strategy").asString()).isEqualTo("TEXT");
        assertThat(element(page, "accessibleName", "Pay: \"now\"").at("/verification").asString()).isEqualTo("VERIFIED");
        assertThat(page.get("elements").valueStream().filter(e -> e.path("verification").asString().equals("UNVERIFIED"))).isNotEmpty();
        assertThat(page.toString()).doesNotContain("Hidden", "typed");
        assertThat(page.toString()).doesNotContain("qa@shop.test");
        assertThat(element(page, "testId", "who").at("/verification").asString()).isEqualTo("VERIFIED");
    }

    @Test
    void controlsSurviveTheElementLimit() {
        JsonNode page = only("/many");
        assertThat(page.get("elements")).hasSize(300);
        assertThat(page.get("errorCode").asString()).isEqualTo("ELEMENT_LIMIT_REACHED");
        assertThat(element(page, "accessibleName", "Last")).isNotNull();
    }

    @Test
    void everyPageStartsClean() {
        var parts = discover(Duration.ofSeconds(60), "[]", "/health", "/cookie", "/cookie");
        assertThat(parts).allSatisfy(p -> assertThat(p.route().toString()).contains("Cookie none"));
    }

    private static final String SIGN_IN = """
            [{"stepKey":"S1","timeoutSeconds":5,"action":"NAVIGATE","relativePath":"/form"},
             {"stepKey":"S2","timeoutSeconds":5,"action":"FILL","valueRef":"EMAIL","locator":{"strategy":"LABEL","value":"Email address","exact":true}},
             {"stepKey":"S3","timeoutSeconds":5,"action":"FILL","valueRef":"PASS","locator":{"strategy":"LABEL","value":"Password","exact":true}},
             {"stepKey":"S4","timeoutSeconds":5,"action":"CLICK","locator":{"strategy":"ROLE","role":"button","value":"Sign in","exact":true}}]""";

    @Test
    void aJourneyReachesTheSignedInState() {
        JsonNode page = journey(SIGN_IN, "/form", "/account");
        assertThat(page.get("route").asString()).isEqualTo("/account");
        assertThat(element(page, "accessibleName", "Sign out").get("stateKey").asString()).isEqualTo("signed-in");
    }

    @Test
    void journeysStopAtTheFirstProblem() {
        assertThat(journey(SIGN_IN, "/form").get("errorCode").asString()).as("/account is not approved").isEqualTo("STEP_S4_PAGE_NOT_ALLOWED");
        assertThat(journey(SIGN_IN.replace("PASS", "GONE"), "/form").get("errorCode").asString()).isEqualTo("STEP_S3_REFERENCE_MISSING");
        assertThat(journey(SIGN_IN.replace("\"Sign in\"", "\"Add\""), "/form").get("errorCode").asString()).isEqualTo("STEP_S4_AMBIGUOUS");
        assertThat(journey(SIGN_IN.replace("\"Sign in\"", "\"Nope\""), "/form").get("errorCode").asString()).isEqualTo("STEP_S4_NOT_FOUND");
    }

    @Test
    void aViewThatLoadsInsideThePageIsReadWhenItIsReady() {
        JsonNode page = journey("""
                [{"stepKey":"S1","timeoutSeconds":5,"action":"NAVIGATE","relativePath":"/app"},
                 {"stepKey":"S2","timeoutSeconds":5,"action":"CLICK","locator":{"strategy":"ROLE","role":"button","value":"Open cart","exact":true}}]""",
                "/app", "/cart");
        assertThat(page.get("route").asString()).isEqualTo("/cart");
        assertThat(element(page, "accessibleName", "Pay").at("/verification").asString()).isEqualTo("VERIFIED");
        assertThat(page.toString()).doesNotContain("Loading");
    }

    @Test
    void aPageThatNeverRestsIsStillRead() {
        long start = System.nanoTime();
        assertThat(element(only("/polling"), "accessibleName", "Clock")).isNotNull();
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(20));
    }

    @Test
    void theBrowserCannotSeeOurSettings() throws Exception {
        assertThat(System.getenv("RG_QA_PASSWORD")).as("set by verify-browser.sh").isNotBlank();
        var guard = new TargetGuard(SHOP, "shop.test", host -> new InetAddress[] {InetAddress.getByName(ip)});
        try (var session = new BrowserSession(guard.check(SHOP), new PagePolicy(SHOP, List.of("/ok"), null), Duration.ofSeconds(30))) {
            session.visit(session.open(false), "/ok", false);
            int browsers = 0;
            for (var process : ProcessHandle.current().descendants().toList()) {
                if (process.info().command().orElse("").contains("headless")) {
                    browsers++;
                    assertThat(Files.readString(Path.of("/proc/" + process.pid() + "/environ"), StandardCharsets.ISO_8859_1)).doesNotContain("RG_QA");
                }
            }
            assertThat(browsers).isPositive();
        }
    }
}
