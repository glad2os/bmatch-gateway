package io.bmatch.gateway.components;

import io.bmatch.gateway.services.JwtService;
import io.bmatch.gateway.services.UserService;
import io.jsonwebtoken.ExpiredJwtException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpCookie;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SecurityContextRepositoryTest {

    private static MockServerWebExchange exchange(String path, boolean withCookie) {
        MockServerHttpRequest.BaseBuilder<?> request = MockServerHttpRequest.get(path);
        if (withCookie) request.cookie(new HttpCookie("token", "expired"));
        return MockServerWebExchange.from(request.build());
    }

    @Test
    void anExpiredAccessCookieDoesNotBlockRefresh() {
        JwtService jwtService = mock(JwtService.class);
        when(jwtService.getClaimsFromToken("expired"))
                .thenThrow(new ExpiredJwtException(null, null, "expired"));
        SecurityContextRepository repository = new SecurityContextRepository(
                mock(AuthenticationManager.class), mock(UserService.class), jwtService);

        assertTrue(repository.load(exchange("/api/user/refresh", true)).blockOptional().isEmpty());
    }

    @Test
    void anExpiredAccessCookieStillRejectsProtectedEndpoints() {
        JwtService jwtService = mock(JwtService.class);
        when(jwtService.getClaimsFromToken("expired"))
                .thenThrow(new ExpiredJwtException(null, null, "expired"));
        SecurityContextRepository repository = new SecurityContextRepository(
                mock(AuthenticationManager.class), mock(UserService.class), jwtService);

        MockServerWebExchange exchange = exchange("/api/user/profile", true);
        assertTrue(repository.load(exchange).blockOptional().isEmpty());
        assertNotNull(exchange.getResponse().getStatusCode());
    }
}
