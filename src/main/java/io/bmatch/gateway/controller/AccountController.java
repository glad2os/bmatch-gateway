package io.bmatch.gateway.controller;

import io.bmatch.gateway.dto.ApiResponse;
import io.bmatch.gateway.services.AccountDataService;
import io.bmatch.gateway.services.MailService;
import io.bmatch.gateway.services.OneTimeTokenService;
import io.bmatch.gateway.services.RateLimitService;
import io.bmatch.gateway.services.RefreshTokenService;
import io.bmatch.gateway.services.RedisUserService;
import io.bmatch.gateway.services.UserService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Mono;

import java.security.Principal;
import java.time.Duration;
import java.util.Map;

// Password reset and email confirmation. Both links carry single-use tokens from Redis.
@RestController
@RequestMapping("/api/user")
public class AccountController {

    private static final Duration TOKEN_TTL = Duration.ofMinutes(30);

    private final UserService userService;
    private final OneTimeTokenService tokens;
    private final RefreshTokenService refreshTokens;
    private final MailService mailService;
    private final RateLimitService rateLimitService;
    private final RedisUserService redisUserService;
    private final AccountDataService accountDataService;
    private final String frontendUrl;

    public AccountController(UserService userService, OneTimeTokenService tokens, RefreshTokenService refreshTokens,
                             MailService mailService, RateLimitService rateLimitService,
                             RedisUserService redisUserService, AccountDataService accountDataService,
                             @Value("${bmatch.frontendUrl}") String frontendUrl) {
        this.userService = userService;
        this.tokens = tokens;
        this.refreshTokens = refreshTokens;
        this.mailService = mailService;
        this.rateLimitService = rateLimitService;
        this.redisUserService = redisUserService;
        this.accountDataService = accountDataService;
        this.frontendUrl = frontendUrl;
    }

    public record ForgotRequest(@Email String email) {
    }

    public record ResetRequest(@NotBlank String token, @Size(min = 6, max = 72) String password) {
    }

    // Always 202 so the response does not reveal whether the address is registered.
    @PostMapping("/password/forgot")
    public Mono<ResponseEntity<ApiResponse>> forgot(@Valid @RequestBody ForgotRequest request, ServerHttpRequest http) {
        return rateLimitService.isAllowed(http, "forgot", 5, Duration.ofMinutes(10))
                .flatMap(allowed -> {
                    if (!allowed) {
                        return Mono.just(ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                                .body(new ApiResponse("Too many requests, try again later", 429)));
                    }
                    String sent = "If the address exists, a reset link was sent";
                    return userService.findUserByEmail(request.email())
                            .flatMap(user -> tokens.issue("reset", String.valueOf(user.getId()), TOKEN_TTL)
                                    .flatMap(token -> mailService.send(user.getEmail(), "Reset your BubbleMatch password",
                                            "Open this link within 30 minutes: " + frontendUrl + "/reset-password?token=" + token))
                                    .thenReturn(user))
                            .onErrorResume(error -> Mono.empty())
                            .thenReturn(ResponseEntity.status(HttpStatus.ACCEPTED)
                                    .body(new ApiResponse(sent, HttpStatus.ACCEPTED.value())));
                });
    }

    @PostMapping("/password/reset")
    public Mono<ResponseEntity<ApiResponse>> reset(@Valid @RequestBody ResetRequest request) {
        return tokens.consume("reset", request.token())
                .flatMap(userId -> userService.resetPassword(userId, request.password())
                        .flatMap(user -> refreshTokens.revokeAll(userId)))
                .map(ignored -> ResponseEntity.ok(new ApiResponse("Password changed", 200)))
                .defaultIfEmpty(ResponseEntity.status(HttpStatus.BAD_REQUEST)
                        .body(new ApiResponse("The link is invalid or expired", 400)));
    }

    public record DeleteRequest(@NotBlank String password) {
    }

    // A machine-readable copy of everything the account owns: profile, analysed games and replays.
    @GetMapping("/export")
    public Mono<ResponseEntity<Map<String, Object>>> export(Principal principal) {
        if (principal == null) return Mono.just(ResponseEntity.status(HttpStatus.UNAUTHORIZED).build());
        return accountDataService.export(Long.parseLong(principal.getName())).map(ResponseEntity::ok);
    }

    // Password confirmation is required; replays are anonymised and the account becomes unusable.
    @DeleteMapping
    public Mono<ResponseEntity<ApiResponse>> delete(Principal principal,
                                                    @Valid @RequestBody Mono<DeleteRequest> request) {
        if (principal == null) return Mono.just(ResponseEntity.status(HttpStatus.UNAUTHORIZED).build());
        return request.flatMap(body -> accountDataService.delete(Long.parseLong(principal.getName()), body.password()))
                .thenReturn(ResponseEntity.ok(new ApiResponse("Account deleted", HttpStatus.OK.value())))
                .onErrorResume(BadCredentialsException.class, error ->
                        Mono.just(ResponseEntity.badRequest()
                                .body(new ApiResponse(error.getMessage(), HttpStatus.BAD_REQUEST.value()))));
    }

    // Confirmation may happen on another device; GET keeps the mail link simple.
    @GetMapping("/email/confirm")
    public Mono<ResponseEntity<ApiResponse>> confirm(@RequestParam String token) {
        return tokens.consume("confirm", token)
                .flatMap(userService::verifyEmail)
                // The gameserver caches the flag; without the eviction it would keep rating the
                // account as unverified for up to an hour.
                .flatMap(user -> redisUserService.evict(user.getId()).thenReturn(user))
                .map(ignored -> ResponseEntity.ok(new ApiResponse("Email confirmed", 200)))
                .defaultIfEmpty(ResponseEntity.status(HttpStatus.BAD_REQUEST)
                        .body(new ApiResponse("The link is invalid or expired", 400)));
    }
}
