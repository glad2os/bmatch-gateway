package io.bmatch.gateway.services;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

import io.bmatch.gateway.helpers.auth.TokenHash;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;

/**
 * Opaque, rotating refresh tokens in Redis. Only the SHA-256 of a token is stored, so a Redis
 * dump does not hand out live sessions. Every token belongs to one user and carries the
 * token version it was issued for; a password change bumps the version and revokes the set.
 */
@Service
public class RefreshTokenService {

    static final String KEY_PREFIX = "refresh_token:";
    static final String SET_PREFIX = "refresh_tokens:";
    // A just-rotated token is remembered briefly, so a second tab that refreshes with the old
    // value gets the same new pair instead of losing the session. The plaintext is kept only for
    // this short window; the normal token records still hold hashes.
    static final String REUSE_PREFIX = "refresh_reuse:";

    private final ReactiveStringRedisTemplate redis;
    private final Duration ttl;
    private final Duration reuseTtl;
    private final SecureRandom random = new SecureRandom();

    public RefreshTokenService(ReactiveStringRedisTemplate redis,
                               @Value("${bmatch.refreshTokenDays:7}") long refreshTokenDays,
                               @Value("${bmatch.refreshReuseSeconds:30}") long refreshReuseSeconds) {
        this.redis = redis;
        this.ttl = Duration.ofDays(refreshTokenDays);
        this.reuseTtl = Duration.ofSeconds(refreshReuseSeconds);
    }

    public Mono<String> issue(String userId, int tokenVersion) {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String raw = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        String hash = TokenHash.sha256(raw);

        return redis.opsForValue().set(KEY_PREFIX + hash, userId + ":" + tokenVersion, ttl)
                .then(redis.opsForSet().add(SET_PREFIX + userId, hash))
                .then(redis.expire(SET_PREFIX + userId, ttl))
                .thenReturn(raw);
    }

    /** Validates and consumes a token: used by logout, where no replacement is wanted. */
    public Mono<RefreshToken> consume(String raw) {
        return consumeOld(TokenHash.sha256(raw));
    }

    /**
     * Validates a refresh token and rotates it. A token that was replaced less than reuseTtl ago
     * is accepted again and returns the same replacement, which covers two tabs refreshing at
     * once. Otherwise the old token is deleted and a new one is issued.
     */
    public Mono<Rotation> rotate(String raw) {
        String hash = TokenHash.sha256(raw);
        return redis.opsForValue().get(REUSE_PREFIX + hash)
                .flatMap(this::parseReuse)
                .switchIfEmpty(Mono.defer(() -> consumeOld(hash).flatMap(token ->
                        issue(token.userId(), token.tokenVersion()).flatMap(replacement ->
                                redis.opsForValue().set(REUSE_PREFIX + hash,
                                                token.userId() + ":" + token.tokenVersion() + ":" + replacement, reuseTtl)
                                        .thenReturn(new Rotation(token.userId(), token.tokenVersion(), replacement, false))))));
    }

    private Mono<Rotation> parseReuse(String stored) {
        String[] parts = stored.split(":", 3);
        if (parts.length != 3) return Mono.empty();
        try {
            return Mono.just(new Rotation(parts[0], Integer.parseInt(parts[1]), parts[2], true));
        } catch (NumberFormatException error) {
            return Mono.empty();
        }
    }

    private Mono<RefreshToken> consumeOld(String hash) {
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

    public record RefreshToken(String userId, int tokenVersion) {
    }

    public record Rotation(String userId, int tokenVersion, String token, boolean reused) {
    }
}
