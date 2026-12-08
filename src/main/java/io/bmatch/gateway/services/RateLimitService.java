package io.bmatch.gateway.services;

import io.bmatch.gateway.helpers.auth.TokenHash;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;

/**
 * Fixed-window counters in Redis. Used on the unauthenticated endpoints so that
 * passwords cannot be brute-forced and accounts cannot be mass-registered.
 * Fail-open: a Redis outage must not lock everybody out of signing in.
 */
@Service
public class RateLimitService {

    static final String KEY_PREFIX = "rate_limit:";
    public static final Duration EMAIL_LOGIN_WINDOW = Duration.ofMinutes(5);
    public static final int EMAIL_LOGIN_LIMIT = 5;

    private final ReactiveStringRedisTemplate redis;
    private final List<CidrRange> trustedProxies;

    public RateLimitService(ReactiveStringRedisTemplate redis,
                            @Value("${bmatch.trustedProxies:}") String trustedProxies) {
        this.redis = redis;
        this.trustedProxies = Arrays.stream(trustedProxies.split(","))
                .map(String::trim).filter(proxy -> !proxy.isEmpty()).map(CidrRange::new).toList();
    }

    public Mono<Boolean> isAllowed(ServerHttpRequest request, String scope, int limit, Duration window) {
        return isAllowed(scope + ":ip:" + clientIp(request), limit, window);
    }

    // A second, IP-independent limit so one account cannot be brute-forced from many addresses.
    public Mono<Boolean> isAllowedForEmail(String scope, String email, int limit, Duration window) {
        String normalized = email == null ? "" : email.trim().toLowerCase();
        return isAllowed(scope + ":email:" + TokenHash.sha256(normalized), limit, window);
    }

    private Mono<Boolean> isAllowed(String bucket, int limit, Duration window) {
        String key = KEY_PREFIX + bucket;
        return redis.opsForValue().increment(key)
                .flatMap(count -> count == 1
                        ? redis.expire(key, window).thenReturn(count)
                        : Mono.just(count))
                .map(count -> count <= limit)
                .onErrorReturn(true);
    }

    // X-Forwarded-For is client-controlled unless the direct peer is a configured proxy. Only then
    // the chain is trusted, and the rightmost address that is not itself a proxy is the browser.
    // Proxies are matched by CIDR because ingress pod addresses change between restarts.
    // Gateway binds directly on :8002 in Compose, so its default trusted list is empty.
    String clientIp(ServerHttpRequest request) {
        String remote = request.getRemoteAddress() == null
                ? "unknown"
                : request.getRemoteAddress().getAddress().getHostAddress();
        String forwarded = request.getHeaders().getFirst("X-Forwarded-For");
        if (forwarded == null || forwarded.isBlank() || !isTrustedProxy(remote)) {
            return remote;
        }

        String[] chain = forwarded.split(",");
        for (int i = chain.length - 1; i >= 0; i--) {
            String address = chain[i].trim();
            if (!address.isEmpty() && !isTrustedProxy(address)) return address;
        }
        return remote;
    }

    private boolean isTrustedProxy(String address) {
        return trustedProxies.stream().anyMatch(range -> range.contains(address));
    }

    // One configured entry: a bare address (/32 or /128) or an IPv4/IPv6 CIDR block.
    private record CidrRange(byte[] network, int prefix) {

        CidrRange(String value) {
            this(parse(address(value)), prefix(value));
        }

        private CidrRange(byte[] network, int prefix) {
            if (prefix < 0 || prefix > network.length * 8) {
                throw new IllegalArgumentException("Invalid trusted proxy prefix length: " + prefix);
            }
            this.network = network;
            this.prefix = prefix;
        }

        boolean contains(String address) {
            byte[] candidate;
            try {
                candidate = parse(address);
            } catch (IllegalArgumentException error) {
                // X-Forwarded-For is client-controlled; a malformed hop is not a trusted proxy.
                return false;
            }
            if (candidate.length != network.length) return false;
            int fullBytes = prefix / 8;
            for (int i = 0; i < fullBytes; i++) {
                if (candidate[i] != network[i]) return false;
            }
            int remainder = prefix % 8;
            if (remainder == 0) return true;
            int mask = 0xFF << (8 - remainder);
            return (candidate[fullBytes] & mask) == (network[fullBytes] & mask);
        }

        private static byte[] parse(String value) {
            String address = value.trim();
            int zone = address.indexOf('%');
            if (zone != -1) address = address.substring(0, zone);
            // Only literals are allowed here; getByName would otherwise resolve DNS names.
            if (!address.matches("[0-9a-fA-F:.]+")) {
                throw new IllegalArgumentException("Invalid trusted proxy address: " + value);
            }
            try {
                return InetAddress.getByName(address).getAddress();
            } catch (UnknownHostException error) {
                throw new IllegalArgumentException("Invalid trusted proxy address: " + value, error);
            }
        }

        private static String address(String value) {
            int slash = value.indexOf('/');
            return slash == -1 ? value : value.substring(0, slash);
        }

        private static int prefix(String value) {
            int slash = value.indexOf('/');
            int max = parse(address(value)).length * 8;
            return slash == -1 ? max : Integer.parseInt(value.substring(slash + 1).trim());
        }
    }
}
