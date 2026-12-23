package com.releaseguard.core.environment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import com.releaseguard.core.common.ApiException;
import com.releaseguard.core.common.Checks;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class TargetPolicyTest {

    private static final MockEnvironment LOCAL = profile("local");
    private final TargetPolicy policy = new TargetPolicy("http://buggyshop:3001,https://shop.example.com", LOCAL);

    private static MockEnvironment profile(String name) {
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles(name);
        return environment;
    }

    private static String problem(java.util.function.Consumer<Checks> action) {
        Checks checks = new Checks();
        action.accept(checks);
        ApiException e = catchThrowableOfType(ApiException.class, checks::done);
        return e == null ? "" : e.fieldErrors().getFirst().code();
    }

    @ParameterizedTest
    @CsvSource({"http://buggyshop:3001,http://buggyshop:3001", "HTTP://BuggyShop:3001/,http://buggyshop:3001",
            "' https://shop.example.com:443 ',https://shop.example.com"})
    void approvedAddressesAreStoredInOneForm(String given, String stored) {
        Checks checks = new Checks();
        assertThat(policy.check(checks, given)).isEqualTo(stored);
        checks.done();
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "''|REQUIRED", "buggyshop:3001|SCHEME_NOT_ALLOWED", "//buggyshop:3001|SCHEME_NOT_ALLOWED",
            "file:///etc/passwd|SCHEME_NOT_ALLOWED", "javascript:alert(1)|SCHEME_NOT_ALLOWED",
            "data:text/html,x|SCHEME_NOT_ALLOWED", "ftp://buggyshop:3001|SCHEME_NOT_ALLOWED",
            "http://user:pass@buggyshop:3001|CREDENTIALS_IN_URL", "http://buggyshop:3001@evil.example|CREDENTIALS_IN_URL",
            "http://@buggyshop:3001|CREDENTIALS_IN_URL",
            "http://buggyshop:3001/admin|PATH_NOT_ALLOWED", "http://buggyshop:3001?x=1|PATH_NOT_ALLOWED",
            "http://buggyshop:3001#x|PATH_NOT_ALLOWED",
            "http://127.0.0.1:3001|IP_NOT_ALLOWED", "http://169.254.169.254|IP_NOT_ALLOWED",
            "http://2130706433|IP_NOT_ALLOWED", "http://0x7f000001|IP_NOT_ALLOWED", "http://0177.0.0.1|IP_NOT_ALLOWED",
            "http://[::1]:3001|URL_INVALID", "http://[::ffff:127.0.0.1]|URL_INVALID",
            "http://buggyshop:99999|URL_INVALID", "http://buggyshop:0|URL_INVALID", "http://buggy%73hop:3001|URL_INVALID",
            "http://buggyshop\\@evil.example|URL_INVALID", "http:///x|PATH_NOT_ALLOWED",
            "http://localhost:3001|TARGET_NOT_ALLOWED", "http://postgres:5432|TARGET_NOT_ALLOWED",
            "http://core-service:8080|TARGET_NOT_ALLOWED", "http://host.docker.internal:3000|TARGET_NOT_ALLOWED",
            "http://buggyshop|TARGET_NOT_ALLOWED", "http://buggyshop:3002|TARGET_NOT_ALLOWED",
            "https://buggyshop:3001|TARGET_NOT_ALLOWED", "http://shop.example.com|TARGET_NOT_ALLOWED",
            "https://shop.example.com.evil.example|TARGET_NOT_ALLOWED", "http://buggyshop.:3001|URL_INVALID"})
    void everythingElseIsRefused(String given, String code) {
        assertThat(problem(checks -> policy.check(checks, given))).isEqualTo(code);
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://localhost:3001", "http://127.0.0.1", "http://metadata.google.internal",
            "http://printer.local", "http://host.docker.internal:3000", "ftp://shop.example.com", "shop.example.com"})
    void anUnsafeApprovedListStopsStartup(String entry) {
        assertThatThrownBy(() -> new TargetPolicy(entry, LOCAL)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void dockerNamesAreTrustedOnlyInTheLocalProfile() {
        assertThatThrownBy(() -> new TargetPolicy("http://buggyshop:3001", profile("shared")))
                .isInstanceOf(IllegalStateException.class);
        assertThat(new TargetPolicy("https://shop.example.com", profile("shared")).allowed()).hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"products", "//evil.example", "/a/../b", "/..", "/a/./b", "/%2e%2e/b", "/%252e%252e/b",
            "/a\\b", "/a b", "/a?b=1", "/a#b", "http://evil.example/", "/a//b", "/..;/b", "/a\u0000"})
    void unsafeRoutesAreRefused(String path) {
        assertThat(problem(checks -> TargetPolicy.prefixes(checks, List.of(path)))).isNotEmpty();
        assertThat(problem(checks -> TargetPolicy.healthPath(checks, path))).isNotEmpty();
    }

    @Test
    void routesHaveLimitsAndNoDuplicates() {
        Checks checks = new Checks();
        assertThat(TargetPolicy.prefixes(checks, List.of("/", "/products", " /products ", "/a-b_c.d~e"))).hasSize(3);
        checks.done();
        assertThat(problem(c -> TargetPolicy.prefixes(c, List.of()))).isEqualTo("REQUIRED");
        assertThat(problem(c -> TargetPolicy.prefixes(c, Collections.nCopies(21, "/a")))).isEqualTo("TOO_MANY");
        assertThat(problem(c -> TargetPolicy.prefixes(c, Collections.singletonList(null)))).isEqualTo("REQUIRED");
    }
}
