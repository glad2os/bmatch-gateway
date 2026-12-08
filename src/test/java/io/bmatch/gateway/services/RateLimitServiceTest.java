package io.bmatch.gateway.services;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.ReactiveValueOperations;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import reactor.core.publisher.Mono;

import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class RateLimitServiceTest {

    private static ServerHttpRequest request(String forwarded, String remote) {
        MockServerHttpRequest.BaseBuilder<?> builder = MockServerHttpRequest.get("/")
                .remoteAddress(new InetSocketAddress(remote, 1234));
        if (forwarded != null) builder.header("X-Forwarded-For", forwarded);
        return builder.build();
    }

    private static RateLimitService service(String trustedProxies) {
        return new RateLimitService(mock(ReactiveStringRedisTemplate.class), trustedProxies);
    }

    @Test
    void aForgedForwardedHeaderIsIgnoredWithoutATrustedProxy() {
        RateLimitService service = service("");

        assertEquals("10.0.0.1", service.clientIp(request("203.0.113.7, 10.0.0.1", "10.0.0.1")));
    }

    @Test
    void aTrustedProxyHeaderUsesTheRightmostUntrustedAddress() {
        RateLimitService service = service("10.0.0.1");

        // The leftmost value is client-controlled; only the hop added by our proxy is trustworthy.
        assertEquals("203.0.113.7",
                service.clientIp(request("198.51.100.9, 203.0.113.7, 10.0.0.1", "10.0.0.1")));
    }

    @Test
    void aChainOfTrustedProxiesFallsBackToThePeer() {
        RateLimitService service = service("10.0.0.1,10.0.0.2");

        assertEquals("10.0.0.2", service.clientIp(request("10.0.0.1, 10.0.0.2", "10.0.0.2")));
    }

    @Test
    void anAddressInsideATrustedCidrUsesTheForwardedChain() {
        RateLimitService service = service("10.42.0.0/16");

        assertEquals("203.0.113.7", service.clientIp(request("203.0.113.7", "10.42.7.13")));
        assertEquals("10.43.7.13", service.clientIp(request("203.0.113.7", "10.43.7.13")));
    }

    @Test
    void aMalformedForwardedHopIsNotTreatedAsATrustedProxy() {
        RateLimitService service = service("10.42.0.0/16");

        assertEquals("not-an-ip", service.clientIp(request("not-an-ip", "10.42.1.5")));
    }

    @Test
    @SuppressWarnings("unchecked")
    void withoutATrustedProxyDifferentForwardedAddressesShareThePeerKey() {
        ReactiveStringRedisTemplate redis = mock(ReactiveStringRedisTemplate.class);
        ReactiveValueOperations<String, String> ops = mock(ReactiveValueOperations.class);
        when(redis.opsForValue()).thenReturn(ops);
        AtomicLong count = new AtomicLong();
        when(ops.increment(anyString())).thenAnswer(ignored -> Mono.just(count.incrementAndGet()));
        when(redis.expire(anyString(), any(Duration.class))).thenReturn(Mono.just(true));
        RateLimitService service = new RateLimitService(redis, "");

        assertTrue(service.isAllowed(request("203.0.113.7", "10.0.0.1"), "login", 10, Duration.ofMinutes(1)).block());
        assertTrue(service.isAllowed(request("198.51.100.9", "10.0.0.1"), "login", 10, Duration.ofMinutes(1)).block());

        ArgumentCaptor<String> keys = ArgumentCaptor.forClass(String.class);
        verify(ops, times(2)).increment(keys.capture());
        assertEquals(keys.getAllValues().get(0), keys.getAllValues().get(1));
    }

    @Test
    @SuppressWarnings("unchecked")
    void theEmailLimitCountsOneAccountIndependentlyOfTheAddress() {
        ReactiveStringRedisTemplate redis = mock(ReactiveStringRedisTemplate.class);
        ReactiveValueOperations<String, String> ops = mock(ReactiveValueOperations.class);
        when(redis.opsForValue()).thenReturn(ops);
        AtomicLong count = new AtomicLong();
        when(ops.increment(anyString())).thenAnswer(ignored -> Mono.just(count.incrementAndGet()));
        when(redis.expire(anyString(), any(Duration.class))).thenReturn(Mono.just(true));
        RateLimitService service = new RateLimitService(redis, "");

        assertTrue(service.isAllowedForEmail("login", "Victim@Example.com", 2, Duration.ofMinutes(5)).block());
        assertTrue(service.isAllowedForEmail("login", " victim@example.com ", 2, Duration.ofMinutes(5)).block());
        assertFalse(service.isAllowedForEmail("login", "VICTIM@example.com", 2, Duration.ofMinutes(5)).block());

        ArgumentCaptor<String> keys = ArgumentCaptor.forClass(String.class);
        verify(ops, times(3)).increment(keys.capture());
        assertEquals(1, List.copyOf(new java.util.LinkedHashSet<>(keys.getAllValues())).size(),
                "every address uses the same key for one email");
    }
}
