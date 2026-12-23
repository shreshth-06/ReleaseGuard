package com.releaseguard.worker.browser;

public class Refused extends RuntimeException {

    private final String code;

    public Refused(String code) {
        super(code);
        this.code = code;
    }

    public String code() {
        return code;
    }
}
