package com.releaseguard.worker.browser;

import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.microsoft.playwright.PlaywrightException;
import com.microsoft.playwright.Request;
import com.microsoft.playwright.Response;
import com.microsoft.playwright.TimeoutError;
import com.microsoft.playwright.options.ServiceWorkerPolicy;
import com.microsoft.playwright.options.WaitUntilState;
import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class BrowserSession implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(BrowserSession.class);
    private static final double STEP_MS = 10_000;
    private static final Duration SETTLE = Duration.ofSeconds(6);
    private static final Duration QUIET = Duration.ofMillis(500);
    private static final String CONTENT = """
            () => { const t = document.readyState + document.getElementsByTagName('*').length + '|' + (document.body ? document.body.innerText : '');
            let h = 0; for (let i = 0; i < t.length; i++) h = (h * 31 + t.charCodeAt(i)) | 0; return h + ':' + t.length; }""";
    private static final int HEALTH_BYTES = 64 * 1024;

    private final ScheduledExecutorService watchdog = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "browser-watchdog");
        thread.setDaemon(true);
        return thread;
    });
    private final TargetGuard.Target target;
    private final PagePolicy policy;
    private final Map<Page, Set<Request>> requests = new HashMap<>();
    private volatile String ended;
    private ScheduledFuture<?> limit;
    private ProcessHandle driver;
    private Playwright playwright;
    private Browser browser;

    public BrowserSession(TargetGuard.Target target, PagePolicy policy, Duration limit) {
        this.target = target;
        this.policy = policy;
        limit(limit);
        try {
            playwright = start();
            browser = playwright.chromium().launch(new BrowserType.LaunchOptions().setHeadless(true)
                    .setEnv(Map.of("HOME", "/tmp", "PATH", "/usr/bin:/bin"))
                    .setArgs(List.of("--host-resolver-rules=" + target.resolverRules(), "--no-proxy-server",
                            "--force-webrtc-ip-handling-policy=disable_non_proxied_udp")));
        } catch (RuntimeException e) {
            log.error("The browser did not start: {}", String.valueOf(e.getMessage()).lines().limit(12).toList());
            close();
            throw problem(e);
        }
    }

    private Playwright start() {
        synchronized (BrowserSession.class) {
            Set<ProcessHandle> before = ProcessHandle.current().children().collect(Collectors.toSet());
            try {
                return Playwright.create();
            } finally {
                driver = ProcessHandle.current().children().filter(p -> !before.contains(p)).findFirst().orElse(null);
            }
        }
    }

    public synchronized void limit(Duration time) {
        if (limit != null) {
            limit.cancel(false);
        }
        limit = watchdog.schedule(() -> abort("TIME_LIMIT_REACHED"), Math.max(1, time.toMillis()), TimeUnit.MILLISECONDS);
    }

    boolean over() {
        return ended != null;
    }

    public void abort(String code) {
        if (ended == null) {
            ended = code;
        }
        endProcesses();
    }

    public Page open(boolean healthOnly) {
        BrowserContext context = browser.newContext(new Browser.NewContextOptions().setAcceptDownloads(false)
                .setServiceWorkers(ServiceWorkerPolicy.BLOCK).setLocale("en-US").setTimezoneId("UTC"));
        context.setDefaultTimeout(STEP_MS);
        Page page = context.newPage();
        context.onPage(Page::close);
        Set<Request> loading = new HashSet<>();
        requests.put(page, loading);
        page.onRequest(loading::add);
        page.onRequestFinished(loading::remove);
        page.onRequestFailed(loading::remove);
        context.route("**/*", route -> {
            if (allowed(route.request(), healthOnly)) {
                route.resume();
            } else {
                route.abort("blockedbyclient");
            }
        });
        return page;
    }

    private boolean allowed(Request request, boolean healthOnly) {
        String url = request.url();
        if (!policy.sameOrigin(url)) {
            return false;
        }
        return !request.isNavigationRequest() || (healthOnly ? policy.isHealth(policy.path(url)) : policy.allowsPage(url));
    }

    public Response visit(Page page, String path, boolean healthOnly) {
        return visit(page, path, healthOnly, STEP_MS * 1.5);
    }

    Response visit(Page page, String path, boolean healthOnly, double timeout) {
        String url = target.origin() + path;
        if (!(healthOnly ? policy.isHealth(path) : policy.allowsPage(url))) {
            throw new Refused("PAGE_NOT_ALLOWED");
        }
        try {
            Response response = page.navigate(url, new Page.NavigateOptions().setWaitUntil(WaitUntilState.LOAD).setTimeout(timeout));
            if (!(healthOnly ? policy.sameOrigin(page.url()) && policy.isHealth(policy.path(page.url())) : policy.allowsPage(page.url()))) {
                throw new Refused("REDIRECT_BLOCKED");
            }
            if (response == null) {
                throw new Refused("NO_RESPONSE");
            }
            if (response.status() >= 400) {
                throw new Refused("HTTP_" + response.status());
            }
            return response;
        } catch (PlaywrightException e) {
            throw problem(e);
        }
    }

    public void settle(Page page) {
        Set<Request> loading = requests.getOrDefault(page, Set.of());
        long end = System.nanoTime() + SETTLE.toNanos();
        long quietSince = System.nanoTime();
        Object before = null;
        while (System.nanoTime() < end && System.nanoTime() - quietSince < QUIET.toNanos()) {
            Object now;
            try {
                page.waitForTimeout(100);
                now = page.evaluate(CONTENT);
            } catch (PlaywrightException e) {
                if (ended != null || page.isClosed()) {
                    throw problem(e);
                }
                now = null;
            }
            if (now == null || !now.equals(before) || !loading.isEmpty()) {
                quietSince = System.nanoTime();
            }
            before = now;
        }
        check(page);
    }

    public void check(Page page) {
        if (page.url().startsWith("chrome-error:")) {
            throw new Refused("REDIRECT_BLOCKED");
        }
        if (!policy.allowsPage(page.url())) {
            throw new Refused("PAGE_NOT_ALLOWED");
        }
    }

    public String path(Page page) {
        return policy.path(page.url());
    }

    public String health(String path) {
        Page page = open(true);
        try {
            Response response = visit(page, path, true);
            byte[] body = response.body();
            return body.length > HEALTH_BYTES ? "" : new String(body, java.nio.charset.StandardCharsets.UTF_8);
        } catch (PlaywrightException e) {
            throw problem(e);
        } finally {
            end(page);
        }
    }

    public void end(Page page) {
        requests.remove(page);
        try {
            page.context().close();
        } catch (PlaywrightException e) {
            // Shreshth :: The browser is already gone; close() ends what is left.
        }
    }

    public Refused problem(RuntimeException e) {
        if (e instanceof Refused refused) {
            return refused;
        }
        if (ended != null) {
            return new Refused(ended);
        }
        if (e instanceof TimeoutError) {
            return new Refused("TIMEOUT");
        }
        String message = String.valueOf(e.getMessage());
        if (message.contains("ERR_CONNECTION") || message.contains("ERR_ADDRESS_UNREACHABLE") || message.contains("ERR_EMPTY_RESPONSE")) {
            return new Refused("CONNECTION_FAILED");
        }
        if (message.contains("ERR_NAME_NOT_RESOLVED") || message.contains("ERR_BLOCKED_BY_CLIENT") || message.contains("ERR_TOO_MANY_REDIRECTS")) {
            return new Refused("REDIRECT_BLOCKED");
        }
        if (message.contains("ERR_CERT") || message.contains("ERR_SSL")) {
            return new Refused("CERTIFICATE_INVALID");
        }
        return new Refused("BROWSER_FAILED");
    }

    @Override
    public void close() {
        watchdog.shutdownNow();
        try {
            if (browser != null && ended == null) {
                browser.close();
            }
            if (playwright != null && ended == null) {
                playwright.close();
            }
        } catch (RuntimeException e) {
            // Shreshth :: Ended below either way.
        }
        endProcesses();
    }

    private void endProcesses() {
        ProcessHandle root = driver;
        if (root != null) {
            List<ProcessHandle> all = root.descendants().toList();
            root.destroyForcibly();
            all.forEach(ProcessHandle::destroyForcibly);
        }
    }
}
