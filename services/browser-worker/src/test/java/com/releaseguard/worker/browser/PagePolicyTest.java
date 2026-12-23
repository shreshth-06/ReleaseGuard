package com.releaseguard.worker.browser;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PagePolicyTest {

    private static final String SHOP = "http://shop.test:3001";
    private final PagePolicy policy = new PagePolicy(SHOP, List.of("/products", "/cart/"), "/health");

    @ParameterizedTest
    @ValueSource(strings = {"/products", "/products/", "/products/7?x=1#top", "/cart"})
    void allowed(String path) {
        assertThat(policy.allowsPage(SHOP + path)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {"/", "", "/productsx", "/admin", "/health", "/products/../admin", "/products/%2e%2e/admin",
            "/products/%252e%252e/admin", "/products%2fadmin", "/products//x", "/products/..%5cadmin"})
    void refused(String path) {
        assertThat(policy.allowsPage(SHOP + path)).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://shop.test:30011/products", "http://shop.test/products", "https://shop.test:3001/products",
            "http://shop.test:3001@evil.example/products", "http://shop.test:3001.evil.example/products",
            "file:///products", "data:text/html,x", "about:blank"})
    void otherAddresses(String url) {
        assertThat(policy.allowsPage(url)).isFalse();
    }

    @ParameterizedTest
    @ValueSource(strings = {"/health", "/health/", "/HEALTH", "/health/live", "/health?full=1", "/health#x"})
    void theHealthPageIsNeverAPageEvenWhenEverythingIsAllowed(String path) {
        var open = new PagePolicy(SHOP, List.of("/"), "/health");
        assertThat(open.allowsPage(SHOP + path)).isFalse();
        assertThat(open.allowsPage(SHOP + "/healthy-food")).isTrue();
    }

    @Test
    void readsPlaywrightsDescriptions() {
        assertThat(PageInspector.roleAndName("- button \"Sign in\" [disabled]")).containsExactly("button", "Sign in");
        assertThat(PageInspector.roleAndName("- 'button \"Pay: now\"'")).containsExactly("button", "Pay: now");
        assertThat(PageInspector.roleAndName("- button \"Say \\\"hi\\\"\"")).containsExactly("button", "Say \"hi\"");
        assertThat(PageInspector.roleAndName("- textbox \"Password\": typed-secret")).containsExactly("textbox", "Password");
        assertThat(PageInspector.roleAndName("- link \"Cart\":\n  - /url: /cart")).containsExactly("link", "Cart");
        assertThat(PageInspector.roleAndName("- list:\n  - listitem: one")).containsExactly("list", null);
        assertThat(PageInspector.roleAndName("- text: hello")).containsExactly(null, null);
        assertThat(PageInspector.roleAndName("")).containsExactly(null, null);
    }

    @Test
    void knownValuesAreRemovedAndOnlyOurOwnVariablesAreRead() {
        var secrets = new Secrets(Map.of("QA", "env:RG_QA", "BAD", "env:PATH", "GONE", "env:RG_GONE"),
                Map.of("RG_QA", "Top-Secret", "PATH", "/bin")::get);
        assertThat(secrets.clean("hello top-secret!")).isNull();
        assertThat(secrets.clean("hello")).isEqualTo("hello");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> secrets.get("BAD")).hasMessage("REFERENCE_MISSING");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> secrets.get("GONE")).hasMessage("REFERENCE_MISSING");
    }
}
