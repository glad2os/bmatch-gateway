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

    public AdminService(DatabaseClient databaseClient, ReactiveStringRedisTemplate redis,
                        RedisUserService redisUserService) {
        this.databaseClient = databaseClient;
        this.redis = redis;
        this.redisUserService = redisUserService;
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
        return update("UPDATE users SET is_account_non_locked = $2 WHERE id = $1", userId, !banned)
                .flatMap(rows -> rows == 0 ? Mono.empty() : redisUserService.evict(userId).thenReturn(rows));
    }

    private Mono<Long> update(String sql, long userId, Object value) {
        return databaseClient.sql(sql)
                .bind("$1", userId)
                .bind("$2", value)
                .fetch().rowsUpdated();
    }
}
