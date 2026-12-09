package io.bmatch.gateway.controller;

import io.bmatch.gateway.services.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AccountControllerTest {

    private UserService userService;
    private OneTimeTokenService tokens;
    private RateLimitService rateLimit;
    private AccountDataService accountDataService;
    private WebTestClient client;
    private WebTestClient signedIn;

    @BeforeEach
    void setUp() {
        userService = mock(UserService.class);
        tokens = mock(OneTimeTokenService.class);
        rateLimit = mock(RateLimitService.class);
        accountDataService = mock(AccountDataService.class);
        when(rateLimit.isAllowed(any(), anyString(), anyInt(), any())).thenReturn(Mono.just(true));
        when(userService.findUserByEmail(anyString())).thenReturn(Mono.empty());
        AccountController controller = new AccountController(userService, tokens,
                mock(RefreshTokenService.class), mock(MailService.class), rateLimit,
                mock(RedisUserService.class), accountDataService, "http://localhost:5173");
        client = WebTestClient.bindToController(controller).build();
        signedIn = WebTestClient.bindToController(controller)
                .webFilter((exchange, chain) -> chain.filter(exchange.mutate()
                        .principal(Mono.just(new UsernamePasswordAuthenticationToken("7", null, List.of()))).build()))
                .build();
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

    @Test
    void exportRequiresASession() {
        client.get().uri("/api/user/export").exchange().expectStatus().isUnauthorized();
    }

    @Test
    void deleteNeedsTheRightPassword() {
        when(accountDataService.delete(7L, "wrong"))
                .thenReturn(Mono.error(new BadCredentialsException("Current password is incorrect")));
        signedIn.method(HttpMethod.DELETE).uri("/api/user")
                .contentType(MediaType.APPLICATION_JSON).bodyValue(Map.of("password", "wrong"))
                .exchange().expectStatus().isBadRequest()
                .expectBody().jsonPath("$.message").isEqualTo("Current password is incorrect");

        when(accountDataService.delete(7L, "right")).thenReturn(Mono.empty());
        signedIn.method(HttpMethod.DELETE).uri("/api/user")
                .contentType(MediaType.APPLICATION_JSON).bodyValue(Map.of("password", "right"))
                .exchange().expectStatus().isOk();
    }
}
