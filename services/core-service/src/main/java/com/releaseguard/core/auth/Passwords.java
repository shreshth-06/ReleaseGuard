package com.releaseguard.core.auth;

import com.releaseguard.core.common.Checks;
import java.security.SecureRandom;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.stereotype.Component;

@Component
public class Passwords {

    private static final String LETTERS = "abcdefghjkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private final Argon2PasswordEncoder encoder = Argon2PasswordEncoder.defaultsForSpringSecurity_v5_8();
    private final SecureRandom random = new SecureRandom();
    private final String unknownAccountHash = encoder.encode(temporary());

    public String hash(String password) {
        return encoder.encode(password);
    }

    boolean matches(String password, String hashOrNull) {
        boolean matches = encoder.matches(password, hashOrNull == null ? unknownAccountHash : hashOrNull);
        return matches && hashOrNull != null;
    }

    public String temporary() {
        return random.ints(20, 0, LETTERS.length())
                .collect(StringBuilder::new, (text, i) -> text.append(LETTERS.charAt(i)), StringBuilder::append)
                .toString();
    }

    static void checkNew(Checks checks, String field, String password) {
        if (password == null || password.length() < 12) {
            checks.reject(field, "TOO_SHORT", "Use at least 12 characters.");
        } else if (password.length() > 128) {
            checks.reject(field, "TOO_LONG", "Use at most 128 characters.");
        }
    }
}
