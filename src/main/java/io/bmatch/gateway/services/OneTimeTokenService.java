package io.bmatch.gateway.services;

import io.bmatch.gateway.helpers.auth.TokenHash;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;

/**
 * Single-use tokens in Redis for flows without a session: password reset and email confirmation.
 * Only the hash is stored; consume() removes the token, so replay is impossible.
 */
@Service
public class OneTimeTokenService {

    static final String KEY_PREFIX = "one_time_token:";

    private final ReactiveStringRedisTemplate redis;
    private final SecureRandom random = new SecureRandom();

    public OneTimeTokenService(ReactiveStringRedisTemplate redis) {
        this.redis = redis;
    }

    public Mono<String> issue(String scope, String subject, Duration ttl) {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String raw = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        return redis.opsForValue().set(KEY_PREFIX + scope + ":" + TokenHash.sha256(raw), subject, ttl)
                .thenReturn(raw);
    }

    public Mono<String> consume(String scope, String raw) {
        String key = KEY_PREFIX + scope + ":" + TokenHash.sha256(raw);
        return redis.opsForValue().get(key).flatMap(subject -> redis.delete(key).thenReturn(subject));
    }
}
