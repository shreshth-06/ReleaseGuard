package com.releaseguard.worker.runs;

import static org.assertj.core.api.Assertions.assertThat;

import com.releaseguard.worker.browser.BrowserSession;
import com.releaseguard.worker.browser.CaseRunner;
import com.releaseguard.worker.browser.PagePolicy;
import com.releaseguard.worker.browser.SecretScanner;
import com.releaseguard.worker.browser.Secrets;
import com.releaseguard.worker.browser.TargetGuard;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.zip.ZipInputStream;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Tag("browser")
class CaseRunnerTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String SHOP = "http://shop.test:3011";
    private static final String EMAIL = "qa.planted@shop.test";
    private static final String PASSWORD = "Planted/Secret+4711";
    private static final CaseRunner.Options ALL = new CaseRunner.Options(5, true, true, true);
    private static String ip;
    private static HttpServer server;

    @BeforeAll
    static void start() throws Exception {
        ip = NetworkInterface.networkInterfaces().flatMap(NetworkInterface::inetAddresses).filter(a -> a instanceof Inet4Address && !a.isLoopbackAddress()).findFirst().orElseThrow().getHostAddress();
        server = HttpServer.create(new InetSocketAddress("0.0.0.0", 3011), 0);
        server.setExecutor(Executors.newCachedThreadPool());
        server.createContext("/", x -> {
            try (x) {
                answer(x);
            } catch (Exception e) {
                // Shreshth :: The browser went away.
            }
        });
        server.start();
    }

    @AfterAll
    static void stop() {
        server.stop(0);
    }

    private static void answer(HttpExchange x) throws Exception {
        String path = x.getRequestURI().getPath();
        int status = path.equals("/broken") ? 503 : 200;
        if (path.equals("/away")) {
            x.getResponseHeaders().set("Location", "http://" + ip + ":3012/x");
            x.sendResponseHeaders(302, -1);
            return;
        }
        if (path.equals("/silent")) {
            Thread.sleep(30_000);
        }
        String body = switch (path) {
            case "/form" -> """
                    <h1>Form</h1><p data-testid=text>  Total:
                       $90.00 </p><label>Name<input id=n></label><label><input type=checkbox>Gift</label>
                    <select aria-label=Size><option value=s>Small<option value=m>Medium</select><button>Twice</button><button>Twice</button>
                    <button onclick="setTimeout(() => document.getElementById('late').textContent='Ready', 700)">Wait</button><p id=late data-testid=late></p>
                    <p data-testid=hidden style="display:none">x</p><div style="position:relative"><button>Covered</button><div style="position:absolute;inset:0"></div></div>
                    <button onclick="location='/away'">Away</button><button onclick="while(true);">Hang</button>""";
            case "/login" -> """
                    <body style="background:#fff"><h1>Sign in</h1><label>Email<input id=e type=text style="width:400px;height:60px"></label><label>Password<input id=p type=password></label>
                    <button onclick="go()">Sign in</button><script>
                    function go() { const e = document.getElementById('e').value, p = document.getElementById('p').value;
                      console.log('signing in ' + e + ' with ' + p); console.error('b64 ' + btoa(e + ':' + p)); document.cookie = 'session=' + btoa(p);
                      fetch('/api/login/' + encodeURIComponent(p) + '?password=' + encodeURIComponent(p), {method: 'POST', headers: {Authorization: 'Bearer ' + btoa(p)}, body: p});
                      history.pushState(0, '', '/account');
                      document.body.innerHTML = '<h1 data-testid=who>' + e + '</h1><input id=copy style="width:400px;height:60px;display:block"><p data-testid=wrong>Your password is ' + p + '</p><p data-testid=done>Welcome</p>';
                      document.getElementById('copy').value = p; }
                    </script></body>""";
            default -> "<h1>Page</h1>";
        };
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        x.getResponseHeaders().set("Content-Type", "text/html");
        x.sendResponseHeaders(status, bytes.length);
        x.getResponseBody().write(bytes);
    }

    private static Secrets secrets() {
        return new Secrets(Map.of("EMAIL", "env:RG_A", "PASS", "env:RG_B"), Map.of("RG_A", EMAIL, "RG_B", PASSWORD)::get);
    }

    private static BrowserSession open() {
        var target = new TargetGuard(SHOP, "shop.test", h -> new InetAddress[] {InetAddress.getByName(ip)}).check(SHOP);
        return new BrowserSession(target, policy(), Duration.ofSeconds(60));
    }

    private static PagePolicy policy() {
        return new PagePolicy(SHOP, List.of("/form", "/login", "/account", "/broken", "/away", "/silent"), null);
    }

    private static String step(String key, String action, String rest) {
        return "{\"stepKey\":\"" + key + "\",\"timeoutSeconds\":2,\"action\":\"" + action + "\"" + (rest.isEmpty() ? "" : "," + rest.replace('\'', '"')) + "}";
    }

    private static String by(String strategy, String value) {
        return "'locator':{'strategy':'" + strategy + "'," + (strategy.equals("ROLE") ? "'role':'button'," : "") + "'value':'" + value + "','exact':true,'unique':true}";
    }

    private static JsonNode plan(String... steps) {
        return JSON.readTree("{\"steps\":[" + String.join(",", steps) + "],\"expectedAssertions\":[" + step("A1", "ASSERT_URL_PATH", "'expectedPath':'/form'") + "]}");
    }

    private static CaseRunner.Result run(CaseRunner.Options options, JsonNode plan) {
        try (var session = open()) {
            return new CaseRunner(session, policy(), secrets(), options, Instant.now().plusSeconds(60)).run(plan, s -> {
            });
        }
    }

    private static final String OPEN = step("S1", "NAVIGATE", "'relativePath':'/form'");

    @Test
    void everyActionWorks() throws Exception {
        List<String> seen = new ArrayList<>();
        CaseRunner.Result r;
        try (var session = open()) {
            r = new CaseRunner(session, policy(), secrets(), ALL, Instant.now().plusSeconds(60)).run(plan(OPEN, step("S2", "FILL", by("LABEL", "Name") + ",'literal':'Ann'"),
                    step("S3", "ASSERT_VALUE", by("LABEL", "Name") + ",'expectedValue':'Ann'"), step("S4", "CHECK", by("LABEL", "Gift")), step("S5", "UNCHECK", by("LABEL", "Gift")),
                    step("S6", "SELECT_OPTION", by("LABEL", "Size") + ",'option':{'by':'LABEL','value':'Medium'}"), step("S7", "ASSERT_VALUE", by("LABEL", "Size") + ",'expectedValue':'m'"),
                    step("S8", "CLICK", by("ROLE", "Wait")), step("S9", "ASSERT_TEXT", by("TEST_ID", "late") + ",'expectedText':'Ready','matchMode':'EXACT'"),
                    step("S10", "ASSERT_TEXT", by("TEST_ID", "text") + ",'expectedText':'Total: $90.00','matchMode':'EXACT'"),
                    step("S11", "ASSERT_TEXT", by("TEST_ID", "text") + ",'expectedText':'90','matchMode':'CONTAINS'"), step("S12", "ASSERT_COUNT", by("ROLE", "Twice") + ",'expectedCount':2"),
                    step("S13", "ASSERT_COUNT", by("ROLE", "Nothing") + ",'expectedCount':0"), step("S14", "SCREENSHOT", "'label':'Form'"), step("S15", "ASSERT_VISIBLE", by("ROLE", "Wait")),
                    step("S16", "WAIT_FOR_VISIBLE", by("ROLE", "Wait"))), s -> seen.add(s.stepKey() + s.status()));
        }
        assertThat(r.steps()).allSatisfy(s -> assertThat(s.status()).as(s.toString()).isEqualTo("PASSED"));
        assertThat(r.status()).isEqualTo("PASSED");
        assertThat(r.failure()).isNull();
        assertThat(seen).hasSize(17).startsWith("S1PASSED").endsWith("A1PASSED");
        assertThat(r.evidence()).allSatisfy(e -> assertThat(e.content()).as(e.type() + " " + e.reason()).isNotEmpty());
        assertThat(r.evidence().stream().map(CaseRunner.Captured::type)).contains("TRACE_ZIP", "CONSOLE_LOG", "NETWORK_SUMMARY").filteredOn("SCREENSHOT"::equals).hasSize(2);
        for (var e : r.evidence()) {
            if (e.type().equals("TRACE_ZIP")) {
                String text = unzip(e.content());
                assertThat(text).contains("\"type\":\"before\"").doesNotContain("frame-snapshot", "resource-snapshot", "screencast-frame", "<h1>");
            }
        }
        var clean = new SecretScanner(secrets().all());
        assertThat(r.evidence()).allSatisfy(e -> assertThat(clean.scan(e.content(), e.type().equals("TRACE_ZIP"), 10_000_000, 10).code()).as(e.type()).isNull());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            NAVIGATE        | 'relativePath':'/broken'                                           | FAILED    | HTTP_503
            NAVIGATE        | 'relativePath':'/away'                                             | ERROR     | REDIRECT_BLOCKED
            NAVIGATE        | 'relativePath':'/elsewhere'                                        | ERROR     | PAGE_NOT_ALLOWED
            NAVIGATE        | 'relativePath':'/silent'                                           | TIMED_OUT | NAVIGATION_TIMEOUT
            CLICK           | ROLE Nothing                                                       | FAILED    | LOCATOR_NOT_FOUND
            CLICK           | ROLE Twice                                                         | FAILED    | LOCATOR_AMBIGUOUS
            CLICK           | ROLE Covered                                                       | TIMED_OUT | ACTION_TIMEOUT
            CLICK           | ROLE Away                                                          | ERROR     | REDIRECT_BLOCKED
            CLICK           | ROLE Hang                                                          | TIMED_OUT | *
            ASSERT_VISIBLE  | TEST_ID hidden                                                     | FAILED    | NOT_VISIBLE
            ASSERT_VISIBLE  | TEST_ID nothing                                                    | FAILED    | LOCATOR_NOT_FOUND
            ASSERT_TEXT     | TEST_ID text,'expectedText':'Total: $81.00','matchMode':'EXACT'    | FAILED    | ASSERTION_MISMATCH
            ASSERT_COUNT    | ROLE Twice,'expectedCount':1                                       | FAILED    | ASSERTION_MISMATCH
            ASSERT_URL_PATH | 'expectedPath':'/cart'                                             | FAILED    | ASSERTION_MISMATCH
            FILL            | LABEL Name,'valueRef':'GONE'                                       | ERROR     | REFERENCE_MISSING
            """, quoteCharacter = '~')
    void everyProblemHasItsOwnName(String action, String rest, String status, String type) {
        var match = java.util.regex.Pattern.compile("(ROLE|TEST_ID|LABEL) (\\w+)(.*)").matcher(rest);
        CaseRunner.Result r = run(new CaseRunner.Options(5, true, true, true), plan(OPEN, step("S2", action, match.matches() ? by(match.group(1), match.group(2)) + match.group(3) : rest),
                step("S3", "CLICK", by("ROLE", "Wait"))));
        assertThat(r.steps()).hasSize(4);
        assertThat(r.steps().get(1).status()).as(r.steps().get(1).toString()).isEqualTo(status);
        if (!type.equals("*")) {
            assertThat(r.steps().get(1).errorType()).isEqualTo(type);
        }
        assertThat(r.steps().subList(2, 4)).allSatisfy(s -> assertThat(s.status()).isEqualTo("SKIPPED"));
        System.out.println(action + " " + rest + " took " + r.steps().get(1).durationMs() + " of " + Duration.between(r.startedAt(), Instant.now()).toMillis() + " ms");
        assertThat(r.status()).isEqualTo(status);
        assertThat(r.failure()).containsEntry("failedAction", action).containsKeys("errorMessageRedacted", "httpStatusCounts");
        if (status.equals("FAILED")) {
            assertThat(r.evidence()).anySatisfy(e -> assertThat(e.type() + e.stepKey() + (e.content() != null)).isEqualTo("SCREENSHOTS2true"));
        }
    }

    @Test
    void theAccountIsNowhereInTheEvidence() throws Exception {
        String[] signIn = {step("S1", "NAVIGATE", "'relativePath':'/login'"), step("S2", "FILL", by("LABEL", "Email") + ",'valueRef':'EMAIL'"), step("S3", "SCREENSHOT", "'label':'Filled'"),
                step("S4", "FILL", by("LABEL", "Password") + ",'valueRef':'PASS'"), step("S5", "ASSERT_VALUE", by("LABEL", "Password") + ",'expectedValueRef':'PASS'"),
                step("S6", "CLICK", by("ROLE", "Sign in")), step("S7", "WAIT_FOR_VISIBLE", by("TEST_ID", "done")), step("S8", "SCREENSHOT", "'label':'Account'")};
        for (String last : new String[] {step("S9", "ASSERT_VISIBLE", by("TEST_ID", "done")), step("S9", "ASSERT_TEXT", by("TEST_ID", "wrong") + ",'expectedText':'x','matchMode':'EXACT'")}) {
            List<String> steps = new ArrayList<>(List.of(signIn));
            steps.add(last);
            CaseRunner.Result r = run(ALL, plan(steps.toArray(String[]::new)));
            assertThat(r.steps().subList(0, 8)).allSatisfy(s -> assertThat(s.status()).as(s.toString()).isEqualTo("PASSED"));
            none(JSON.writeValueAsString(r.steps()) + JSON.writeValueAsString(r.failure()), "step results");
            assertThat(r.evidence()).anySatisfy(e -> assertThat(e.stepKey() + " " + e.reason()).isEqualTo("S3 SIGN_IN_PHASE"));
            int pictures = 0;
            for (var e : r.evidence()) {
                if (e.content() == null) {
                    continue;
                }
                if (e.type().equals("SCREENSHOT")) {
                    pictures++;
                    masked(e.content());
                } else {
                    boolean trace = e.type().equals("TRACE_ZIP");
                    String text = trace ? unzip(e.content()) : new String(e.content(), StandardCharsets.UTF_8);
                    String code = new SecretScanner(secrets().all()).scan(e.content(), trace, 10_000_000, 10).code();
                    if (trace && last.contains("wrong") && e.stepKey().equals("S9")) {
                        assertThat(text).contains(PASSWORD);
                        assertThat(code).isEqualTo("SECRET_FOUND");
                    } else {
                        none(text, e.type());
                        assertThat(code).as(e.type()).isNull();
                    }
                }
            }
            assertThat(pictures).isEqualTo(2);
            assertThat(r.evidence().stream().filter(e -> e.type().equals("TRACE_ZIP") && e.content() != null).count()).as("a trace before and after sign-in").isGreaterThanOrEqualTo(2);
            assertThat(r.evidence().stream().filter(e -> e.type().equals("CONSOLE_LOG")).map(e -> new String(e.content(), StandardCharsets.UTF_8))).allSatisfy(t -> assertThat(t).contains("[REDACTED]"));
            assertThat(r.evidence().stream().filter(e -> e.type().equals("NETWORK_SUMMARY")).map(e -> new String(e.content(), StandardCharsets.UTF_8)))
                    .allSatisfy(t -> assertThat(t).contains("/api/login/[REDACTED]").doesNotContain("?"));
        }
    }

    private static void none(String text, String where) {
        String base64 = Base64.getEncoder().encodeToString(PASSWORD.getBytes(StandardCharsets.UTF_8)).substring(0, 20);
        assertThat(text).as(where).doesNotContainIgnoringCase(EMAIL).doesNotContain(PASSWORD, "4711", "Planted", "%2F", base64);
    }

    private static void masked(byte[] png) throws Exception {
        BufferedImage picture = ImageIO.read(new ByteArrayInputStream(png));
        int covered = 0;
        for (int x = 0; x < picture.getWidth(); x += 4) {
            for (int y = 0; y < picture.getHeight(); y += 4) {
                covered += new Color(picture.getRGB(x, y)).equals(new Color(0x1a2438)) ? 1 : 0;
            }
        }
        assertThat(covered).as("covered points").isGreaterThan(3_000);
    }

    private static String unzip(byte[] bytes) throws Exception {
        var all = new StringBuilder();
        try (var zip = new ZipInputStream(new ByteArrayInputStream(bytes))) {
            for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                all.append(entry.getName()).append('\n').append(new String(zip.readAllBytes(), StandardCharsets.UTF_8));
            }
        }
        return all.toString();
    }

    @Test
    void whatIsSwitchedOffIsNotCaptured() {
        var r = run(new CaseRunner.Options(5, false, false, false), plan(OPEN, step("S2", "SCREENSHOT", "'label':'Form'")));
        assertThat(r.status()).isEqualTo("PASSED");
        assertThat(r.evidence()).isNotEmpty().allSatisfy(e -> assertThat(e.content() == null ? e.reason() : "content").isEqualTo("CAPTURE_DISABLED"));
    }

    @Test
    void aRunCanBeStoppedAtAnyMomentAndAnotherBrowserIsNotTouched() throws Exception {
        try (var first = open(); var second = open()) {
            var r = CompletableFuture.supplyAsync(() -> new CaseRunner(first, policy(), secrets(), ALL, Instant.now().plusSeconds(60))
                    .run(plan(OPEN, step("S2", "NAVIGATE", "'relativePath':'/silent'")), s -> {
                    }));
            Thread.sleep(2_500);
            long begin = System.nanoTime();
            first.abort("CANCELLED");
            var result = r.get();
            assertThat(Duration.ofNanos(System.nanoTime() - begin)).isLessThan(Duration.ofSeconds(5));
            assertThat(result.status()).isEqualTo("CANCELLED");
            assertThat(new CaseRunner(second, policy(), secrets(), ALL, Instant.now().plusSeconds(60)).run(plan(OPEN), s -> {
            }).status()).isEqualTo("PASSED");
        }
    }
}
