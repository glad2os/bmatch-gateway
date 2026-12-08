package io.bmatch.gateway.controller;

import io.bmatch.gateway.services.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;

import java.util.Map;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AccountControllerTest {

    private UserService userService;
    private OneTimeTokenService tokens;
    private RateLimitService rateLimit;
    private WebTestClient client;

    @BeforeEach
    void setUp() {
        userService = mock(UserService.class);
        tokens = mock(OneTimeTokenService.class);
        rateLimit = mock(RateLimitService.class);
        when(rateLimit.isAllowed(any(), anyString(), anyInt(), any())).thenReturn(Mono.just(true));
        when(userService.findUserByEmail(anyString())).thenReturn(Mono.empty());
        client = WebTestClient.bindToController(new AccountController(userService, tokens,
                mock(RefreshTokenService.class), mock(MailService.class), rateLimit,
                "http://localhost:5173")).build();
    }

    @Test
    void forgotAnswersAcceptedEvenForUnknownAddresses() {
        client.post().uri("/api/user/password/forgot").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("email", "missing@example.com"))
                .exchange().expectStatus().isAccepted()
                .expectBody().jsonPath("$.statusCode").isEqualTo(202);
    }

    @Test
    void resetWithAnUnknownTokenIsBadRequest() {
        when(tokens.consume("reset", "nope")).thenReturn(Mono.empty());
        client.post().uri("/api/user/password/reset").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("token", "nope", "password", "abcdef"))
                .exchange().expectStatus().isBadRequest();
    }
}
