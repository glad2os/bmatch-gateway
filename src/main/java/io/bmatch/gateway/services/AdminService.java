package io.bmatch.gateway.services;

import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

import java.util.List;

@Service
public class AdminService {

    private final DatabaseClient databaseClient;
    private final ReactiveStringRedisTemplate redis;
    private final RedisUserService redisUserService;
    private final RefreshTokenService refreshTokenService;
    private final SessionEventService sessionEvents;

    public AdminService(DatabaseClient databaseClient, ReactiveStringRedisTemplate redis,
                        RedisUserService redisUserService, RefreshTokenService refreshTokenService,
                        SessionEventService sessionEvents) {
        this.databaseClient = databaseClient;
        this.redis = redis;
        this.redisUserService = redisUserService;
        this.refreshTokenService = refreshTokenService;
        this.sessionEvents = sessionEvents;
    }

    // Running games are Redis hashes `Game:<uuid>`; the per-game side keys have extra segments.
    public Mono<List<String>> activeGames() {
        return redis.scan(ScanOptions.scanOptions().match("Game:*").count(500).build())
                .map(key -> key.substring("Game:".length()))
                .filter(uuid -> !uuid.contains(":"))
                .distinct()
                .collectList();
    }

    public Mono<Long> setMmr(long userId, int mmr) {
        if (mmr < 0 || mmr > 10_000) {
            return Mono.error(new IllegalArgumentException("MMR must be 0-10000"));
        }
        return update("UPDATE users SET mmr = $2 WHERE id = $1", userId, mmr)
                .flatMap(rows -> rows == 0 ? Mono.empty() : redisUserService.evict(userId).thenReturn(rows));
    }

    public Mono<Long> setBanned(long userId, boolean banned) {
        if (!banned) {
            return update("UPDATE users SET is_account_non_locked = $2 WHERE id = $1", userId, true)
                    .flatMap(rows -> rows == 0 ? Mono.empty() : redisUserService.evict(userId).thenReturn(rows));
        }
        // A ban must also end the sessions: bumping token_version rejects access tokens that are
        // already issued, and revokeAll drops every refresh token. The cache eviction makes the
        // gameserver read the locked flag on the next handshake/join; the event closes open sockets.
        return databaseClient.sql(
                        "UPDATE users SET is_account_non_locked = false, " +
                                "token_version = COALESCE(token_version, 0) + 1 WHERE id = $1")
                .bind("$1", userId)
                .fetch().rowsUpdated()
                .flatMap(rows -> rows == 0 ? Mono.empty()
                        : refreshTokenService.revokeAll(String.valueOf(userId))
                        .then(redisUserService.evict(userId))
                        .then(sessionEvents.banned(userId))
                        .thenReturn(rows));
    }

    private Mono<Long> update(String sql, long userId, Object value) {
        return databaseClient.sql(sql)
                .bind("$1", userId)
                .bind("$2", value)
                .fetch().rowsUpdated();
    }
}
