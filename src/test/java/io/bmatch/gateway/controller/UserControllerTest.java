package io.bmatch.gateway.controller;

import io.bmatch.gateway.exceptions.UserAlreadyExistsException;
import io.bmatch.gateway.model.User;
import io.bmatch.gateway.services.JwtService;
import io.bmatch.gateway.services.RedisUserService;
import io.bmatch.gateway.services.UserService;
import io.bmatch.gateway.services.RateLimitService;
import io.bmatch.gateway.services.RefreshTokenService;
import io.bmatch.gateway.services.AccountMailService;
import io.bmatch.gateway.services.SessionEventService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;
import java.util.Map;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UserControllerTest {
    private UserService service;
    private RateLimitService rateLimitService;
    private RefreshTokenService refreshTokenService;
    private AccountMailService accountMailService;
    private SessionEventService sessionEvents;
    private JwtService jwtService;
    private WebTestClient client;

    @BeforeEach
    void setUp() {
        service = mock(UserService.class);
        rateLimitService = mock(RateLimitService.class);
        refreshTokenService = mock(RefreshTokenService.class);
        accountMailService = mock(AccountMailService.class);
        when(accountMailService.sendConfirmation(any())).thenReturn(Mono.empty());
        sessionEvents = mock(SessionEventService.class);
        when(sessionEvents.signedOut(anyLong())).thenReturn(Mono.empty());
        when(sessionEvents.passwordChanged(anyLong())).thenReturn(Mono.empty());
        jwtService = mock(JwtService.class);
        when(jwtService.generateToken(anyString(), anyInt())).thenReturn("access-token");
        when(refreshTokenService.issue(anyString(), anyInt())).thenReturn(Mono.just("refresh"));
        when(refreshTokenService.revokeAll(anyString())).thenReturn(Mono.empty());
        when(rateLimitService.isAllowed(any(), anyString(), anyInt(), any())).thenReturn(Mono.just(true));
        when(rateLimitService.isAllowedForEmail(anyString(), anyString(), anyInt(), any())).thenReturn(Mono.just(true));
        client = WebTestClient.bindToController(new UserController(service,
                jwtService, mock(RedisUserService.class), rateLimitService, refreshTokenService, accountMailService,
                sessionEvents, false, 15, 7)).build();
    }

    @Test
    void validatesReactiveRequestBodyAndReturnsApiResponse() {
        for (Map<String, String> body : java.util.List.of(
                Map.of("username", "ab", "email", "test@example.com", "password", "abcdef"),
                Map.of("username", "bad#name", "email", "test@example.com", "password", "abcdef"),
                Map.of("username", "bad/name", "email", "test@example.com", "password", "abcdef"),
                Map.of("username", "valid_name", "email", "invalid", "password", "abcdef"),
                Map.of("username", "valid_name", "email", "test@example.com", "password", "short"),
                Map.of("username", "valid_name", "email", "test@example.com", "password", "x".repeat(73)),
                Map.of("username", "valid_name", "email", "test@example.com"))) {
            client.post().uri("/api/user/create").contentType(MediaType.APPLICATION_JSON).bodyValue(body)
                    .exchange().expectStatus().isBadRequest()
                    .expectBody().jsonPath("$.message").isEqualTo("Invalid registration data")
                    .jsonPath("$.statusCode").isEqualTo(400);
        }
        verifyNoInteractions(service);
    }

    @Test
    void returnsSuccessOrConflict() {
        Map<String, String> body = Map.of("username", "valid_name", "email", "test@example.com", "password", "abcdef");
        when(service.createUser(anyString(), anyString(), anyString())).thenReturn(Mono.just(new User()));
        client.post().uri("/api/user/create").bodyValue(body).exchange().expectStatus().isOk();
        when(service.createUser(anyString(), anyString(), anyString()))
                .thenReturn(Mono.error(new UserAlreadyExistsException("Already exists")));
        client.post().uri("/api/user/create").bodyValue(body).exchange().expectStatus().isEqualTo(409)
                .expectBody().jsonPath("$.message").isEqualTo("Already exists").jsonPath("$.statusCode").isEqualTo(409);
    }

    @Test
    void returnsTooManyRequestsWhenTheIpIsOverTheLimit() {
        when(rateLimitService.isAllowed(any(), anyString(), anyInt(), any())).thenReturn(Mono.just(false));
        client.post().uri("/api/user/login").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("email", "test@example.com", "password", "wrong-pass"))
                .exchange().expectStatus().isEqualTo(429)
                .expectBody().jsonPath("$.message").isEqualTo("Too many requests, try again later");
        verifyNoInteractions(service);
    }

    @Test
    void anEmailLimitRejectsLoginFromAnotherAddress() {
        when(rateLimitService.isAllowedForEmail(eq("login"), eq("victim@example.com"), anyInt(), any()))
                .thenReturn(Mono.just(false));

        client.post().uri("/api/user/login").contentType(MediaType.APPLICATION_JSON)
                .header("X-Forwarded-For", "203.0.113.99")
                .bodyValue(Map.of("email", "victim@example.com", "password", "abcdef"))
                .exchange().expectStatus().isEqualTo(429);
        verifyNoInteractions(service);
    }

    @Test
    void loginSetsHttpOnlyAccessAndRefreshCookies() {
        User user = new User();
        user.setId(7L);
        user.setTokenVersion(0);
        when(service.validateUserByEmailAndPassword("test@example.com", "abcdef")).thenReturn(Mono.just(user));

        client.post().uri("/api/user/login").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("email", "test@example.com", "password", "abcdef"))
                .exchange().expectStatus().isOk()
                .expectHeader().values("Set-Cookie", cookies -> {
                    assertTrue(cookies.stream().anyMatch(c -> c.startsWith("token=access-token") && c.contains("HttpOnly")));
                    assertTrue(cookies.stream().anyMatch(c -> c.startsWith("refresh_token=refresh") && c.contains("HttpOnly")));
                });
    }

    @Test
    void refreshWithoutACookieIsUnauthorized() {
        client.post().uri("/api/user/refresh").exchange().expectStatus().isUnauthorized();
    }

    @Test
    void refreshIsRejectedForALockedAccount() {
        User user = new User();
        user.setId(7L);
        user.setTokenVersion(0);
        user.setEnabled(true);
        user.setAccountNonLocked(false);
        when(refreshTokenService.rotate("refresh")).thenReturn(
                Mono.just(new RefreshTokenService.Rotation("7", 0, "rotated", false)));
        when(service.findUserById("7")).thenReturn(Mono.just(user));

        client.post().uri("/api/user/refresh").cookie("refresh_token", "refresh")
                .exchange().expectStatus().isUnauthorized();
        verify(jwtService, never()).generateToken(anyString(), anyInt());
    }

    @Test
    void logoutRevokesTheRefreshTokenAndClosesOpenSockets() {
        when(refreshTokenService.consume("refresh")).thenReturn(
                Mono.just(new RefreshTokenService.RefreshToken("7", 0)));

        client.post().uri("/api/user/logout").cookie("refresh_token", "refresh")
                .exchange().expectStatus().isOk();
        verify(refreshTokenService).consume("refresh");
        verify(sessionEvents).signedOut(7L);
    }

    @Test
    void rejectsInvalidCredentialsWithUnauthorized() {
        when(service.validateUserByEmailAndPassword(anyString(), anyString()))
                .thenReturn(Mono.error(new BadCredentialsException("Invalid credentials")));
        client.post().uri("/api/user/login").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("email", "test@example.com", "password", "wrong-pass"))
                .exchange().expectStatus().isUnauthorized()
                .expectBody().jsonPath("$.message").isEqualTo("Invalid credentials").jsonPath("$.statusCode").isEqualTo(401);
    }
}
