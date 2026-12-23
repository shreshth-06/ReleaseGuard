package com.releaseguard.worker.browser;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.InetAddress;
import java.net.UnknownHostException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class TargetGuardTest {

    private static final String ALLOWED = "http://buggyshop:3001, https://shop.example.com";

    private static TargetGuard resolvingTo(String... addresses) {
        return new TargetGuard(ALLOWED, "buggyshop", host -> {
            var found = new InetAddress[addresses.length];
            for (int i = 0; i < addresses.length; i++) {
                found[i] = InetAddress.getByName(addresses[i]);
            }
            return found;
        });
    }

    @Test
    void pinsTheBrowserToTheCheckedAddress() {
        assertThat(resolvingTo("172.20.0.5").check("http://buggyshop:3001").resolverRules())
                .isEqualTo("MAP buggyshop:3001 172.20.0.5:3001,MAP * ~NOTFOUND");
        assertThat(resolvingTo("93.184.215.14").check("https://shop.example.com").resolverRules())
                .isEqualTo("MAP shop.example.com:443 93.184.215.14:443,MAP * ~NOTFOUND");
        assertThat(resolvingTo("2606:2800:21f::1").check("https://shop.example.com").resolverRules())
                .startsWith("MAP shop.example.com:443 [2606:2800:21f:0:0:0:0:1]:443,");
    }

    @ParameterizedTest
    @ValueSource(strings = {"http://buggyshop:3002", "https://buggyshop:3001", "http://buggyshop", "http://evil.example",
            "http://buggyshop:3001/", "http://BUGGYSHOP:3001", "http://172.20.0.5:3001", ""})
    void onlyExactListedAddresses(String origin) {
        assertThatThrownBy(() -> resolvingTo("172.20.0.5").check(origin)).hasMessage("TARGET_NOT_ALLOWED");
    }

    @Test
    void anIpAddressIsRefusedEvenWhenListed() {
        var guard = new TargetGuard("http://10.0.0.1:80,http://[::1]:80", "10.0.0.1", InetAddress::getAllByName);
        assertThatThrownBy(() -> guard.check("http://10.0.0.1:80")).hasMessage("TARGET_NOT_ALLOWED");
        assertThatThrownBy(() -> guard.check("http://[::1]:80")).hasMessage("TARGET_NOT_ALLOWED");
    }

    @ParameterizedTest
    @ValueSource(strings = {"127.0.0.1", "0.0.0.0", "169.254.169.254", "224.0.0.1", "255.255.255.255", "::1", "::",
            "fe80::1", "ff02::1", "64:ff9b::a9fe:a9fe", "2002:a9fe:a9fe::", "198.18.0.1", "192.0.2.1"})
    void neverThese(String address) {
        assertThatThrownBy(() -> resolvingTo(address).check("http://buggyshop:3001")).hasMessage("ADDRESS_NOT_ALLOWED");
        assertThatThrownBy(() -> resolvingTo(address).check("https://shop.example.com")).hasMessage("ADDRESS_NOT_ALLOWED");
    }

    @ParameterizedTest
    @ValueSource(strings = {"10.0.0.1", "172.16.0.1", "192.168.1.1", "100.64.0.1", "fd00::1", "::ffff:10.0.0.1"})
    void privateOnlyForNamedHosts(String address) {
        assertThat(resolvingTo(address).check("http://buggyshop:3001")).isNotNull();
        assertThatThrownBy(() -> resolvingTo(address).check("https://shop.example.com")).hasMessage("ADDRESS_NOT_ALLOWED");
    }

    @Test
    void oneBadAnswerAmongGoodOnesIsRefused() {
        assertThatThrownBy(() -> resolvingTo("93.184.215.14", "127.0.0.1").check("https://shop.example.com"))
                .hasMessage("ADDRESS_NOT_ALLOWED");
    }

    @Test
    void unknownHost() {
        var guard = new TargetGuard(ALLOWED, "", host -> {
            throw new UnknownHostException(host);
        });
        assertThatThrownBy(() -> guard.check("http://buggyshop:3001")).hasMessage("HOST_NOT_FOUND");
    }
}
