package io.bmatch.gateway.services;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;

/**
 * Opaque, rotating refresh tokens in Redis. Only the SHA-256 of a token is stored, so a Redis
 * dump does not hand out live sessions. Every token belongs to one user and carries the
 * token version it was issued for; a password change bumps the version and revokes the set.
 */
@Service
public class RefreshTokenService {

    static final String KEY_PREFIX = "refresh_token:";
    static final String SET_PREFIX = "refresh_tokens:";

    private final ReactiveStringRedisTemplate redis;
    private final Duration ttl;
    private final SecureRandom random = new SecureRandom();

    public RefreshTokenService(ReactiveStringRedisTemplate redis,
                               @Value("${bmatch.refreshTokenDays:7}") long refreshTokenDays) {
        this.redis = redis;
        this.ttl = Duration.ofDays(refreshTokenDays);
    }

    public Mono<String> issue(String userId, int tokenVersion) {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String raw = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        String hash = hash(raw);

        return redis.opsForValue().set(KEY_PREFIX + hash, userId + ":" + tokenVersion, ttl)
                .then(redis.opsForSet().add(SET_PREFIX + userId, hash))
                .then(redis.expire(SET_PREFIX + userId, ttl))
                .thenReturn(raw);
    }

    /** Validates and consumes a token: refresh tokens rotate on every use. */
    public Mono<RefreshToken> consume(String raw) {
        String hash = hash(raw);
        return redis.opsForValue().get(KEY_PREFIX + hash).flatMap(stored -> {
            String[] parts = stored.split(":", 2);
            if (parts.length != 2) return Mono.empty();
            return redis.delete(KEY_PREFIX + hash)
                    .then(redis.opsForSet().remove(SET_PREFIX + parts[0], hash))
                    .thenReturn(new RefreshToken(parts[0], Integer.parseInt(parts[1])))
                    .onErrorReturn(new RefreshToken(parts[0], Integer.parseInt(parts[1])));
        });
    }

    /** Ends every session of a user, e.g. after a password change. */
    public Mono<Void> revokeAll(String userId) {
        String setKey = SET_PREFIX + userId;
        return redis.opsForSet().members(setKey)
                .flatMap(hash -> redis.delete(KEY_PREFIX + hash))
                .collectList()
                .flatMap(deleted -> redis.delete(setKey))
                .then();
    }

    static String hash(String raw) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(raw.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public record RefreshToken(String userId, int tokenVersion) {
    }
}
