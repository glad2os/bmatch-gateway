package io.bmatch.gateway.services;

import org.junit.jupiter.api.Test;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;

import java.net.InetSocketAddress;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RateLimitServiceTest {

    @Test
    void takesTheBrowserAddressFromAForwardedHeader() {
        ServerHttpRequest request = MockServerHttpRequest.get("/")
                .header("X-Forwarded-For", "203.0.113.7, 10.0.0.1")
                .remoteAddress(new InetSocketAddress("10.0.0.1", 1234))
                .build();

        assertEquals("203.0.113.7", RateLimitService.clientIp(request));
    }

    @Test
    void fallsBackToTheSocketAddress() {
        ServerHttpRequest request = MockServerHttpRequest.get("/")
                .remoteAddress(new InetSocketAddress("10.0.0.1", 1234))
                .build();

        assertEquals("10.0.0.1", RateLimitService.clientIp(request));
    }
}
