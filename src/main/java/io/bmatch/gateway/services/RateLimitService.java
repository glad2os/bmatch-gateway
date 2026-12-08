package io.bmatch.gateway.services;

import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

import java.time.Duration;

/**
 * Fixed-window counters in Redis. Used on the unauthenticated endpoints so that
 * passwords cannot be brute-forced and accounts cannot be mass-registered.
 * Fail-open: a Redis outage must not lock everybody out of signing in.
 */
@Service
public class RateLimitService {

    static final String KEY_PREFIX = "rate_limit:";

    private final ReactiveStringRedisTemplate redis;

    public RateLimitService(ReactiveStringRedisTemplate redis) {
        this.redis = redis;
    }

    public Mono<Boolean> isAllowed(ServerHttpRequest request, String scope, int limit, Duration window) {
        String key = KEY_PREFIX + scope + ":" + clientIp(request);
        return redis.opsForValue().increment(key)
                .flatMap(count -> count == 1
                        ? redis.expire(key, window).thenReturn(count)
                        : Mono.just(count))
                .map(count -> count <= limit)
                .onErrorReturn(true);
    }

    // Behind the Compose/Kubernetes proxy the socket address is the proxy; the
    // first X-Forwarded-For entry is the browser.
    static String clientIp(ServerHttpRequest request) {
        String forwarded = request.getHeaders().getFirst("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddress() == null
                ? "unknown"
                : request.getRemoteAddress().getAddress().getHostAddress();
    }
}
