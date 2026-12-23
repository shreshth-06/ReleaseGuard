package com.releaseguard.core.auth;

import com.releaseguard.core.common.ApiException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
class LoginThrottle {

    static final int ACCOUNT_FROM_SOURCE = 5;
    static final int SOURCE = 100;
    static final int ACCOUNT = 50;
    private static final Duration WINDOW = Duration.ofMinutes(15);

    // Shreshth :: A refused attempt is not counted, so one blocked person cannot use up the limit of a whole address.
    private static final RedisScript<Long> ATTEMPT = new DefaultRedisScript<>("""
            for i, key in ipairs(KEYS) do
              if tonumber(redis.call('GET', key) or '0') >= tonumber(ARGV[i + 1]) then return 0 end
            end
            for i, key in ipairs(KEYS) do
              if redis.call('INCR', key) == 1 then redis.call('EXPIRE', key, ARGV[1]) end
            end
            return 1""", Long.class);

    private static final RedisScript<Long> SUCCESS = new DefaultRedisScript<>("""
            redis.call('DEL', KEYS[1])
            for i = 2, 3 do
              if tonumber(redis.call('GET', KEYS[i]) or '0') > 0 then redis.call('DECR', KEYS[i]) end
            end
            return 1""", Long.class);

    private final StringRedisTemplate redis;

    LoginThrottle(StringRedisTemplate redis) {
        this.redis = redis;
    }

    void attempt(String account, String source) {
        Long allowed = redis.execute(ATTEMPT, keys(account, source), Long.toString(WINDOW.toSeconds()),
                Integer.toString(ACCOUNT_FROM_SOURCE), Integer.toString(SOURCE), Integer.toString(ACCOUNT));
        if (allowed == null || allowed != 1) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "TOO_MANY_ATTEMPTS",
                    "Too many sign-in attempts. Wait 15 minutes and try again.");
        }
    }

    void succeeded(String account, String source) {
        redis.execute(SUCCESS, keys(account, source));
    }

    private static List<String> keys(String account, String source) {
        return List.of("login:pair:" + hash(account + "|" + source), "login:source:" + source,
                "login:account:" + hash(account));
    }

    private static UUID hash(String text) {
        return UUID.nameUUIDFromBytes(text.getBytes(StandardCharsets.UTF_8));
    }
}
