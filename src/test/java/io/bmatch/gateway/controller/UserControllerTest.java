package io.bmatch.gateway.controller;

import io.bmatch.gateway.exceptions.UserAlreadyExistsException;
import io.bmatch.gateway.model.User;
import io.bmatch.gateway.services.JwtService;
import io.bmatch.gateway.services.RedisUserService;
import io.bmatch.gateway.services.UserService;
import io.bmatch.gateway.services.RateLimitService;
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

class UserControllerTest {
    private UserService service;
    private RateLimitService rateLimitService;
    private WebTestClient client;

    @BeforeEach
    void setUp() {
        service = mock(UserService.class);
        rateLimitService = mock(RateLimitService.class);
        when(rateLimitService.isAllowed(any(), anyString(), anyInt(), any())).thenReturn(Mono.just(true));
        client = WebTestClient.bindToController(new UserController(service,
                mock(JwtService.class), mock(RedisUserService.class), rateLimitService)).build();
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
    void rejectsInvalidCredentialsWithUnauthorized() {
        when(service.validateUserByEmailAndPassword(anyString(), anyString()))
                .thenReturn(Mono.error(new BadCredentialsException("Invalid credentials")));
        client.post().uri("/api/user/login").contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("email", "test@example.com", "password", "wrong-pass"))
                .exchange().expectStatus().isUnauthorized()
                .expectBody().jsonPath("$.message").isEqualTo("Invalid credentials").jsonPath("$.statusCode").isEqualTo(401);
    }
}
