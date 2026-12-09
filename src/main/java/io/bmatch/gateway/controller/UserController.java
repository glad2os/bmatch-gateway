package io.bmatch.gateway.controller;

import io.bmatch.gateway.dto.ChangePasswordRequest;
import io.bmatch.gateway.dto.PublicProfile;
import io.bmatch.gateway.dto.UpdateProfileRequest;
import io.bmatch.gateway.dto.UserProfile;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import io.bmatch.gateway.services.RedisUserService;
import io.bmatch.gateway.services.RateLimitService;
import io.bmatch.gateway.services.RefreshTokenService;
import io.bmatch.gateway.services.SessionEventService;
import io.bmatch.gateway.services.AccountMailService;
import io.bmatch.gateway.helpers.auth.AuthCookies;
import jakarta.validation.Valid;
import jakarta.validation.ValidationException;
import io.bmatch.gateway.exceptions.UserAlreadyExistsException;
import org.springframework.web.server.ServerWebInputException;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpCookie;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;
import io.bmatch.gateway.dto.ApiResponse;
import io.bmatch.gateway.dto.CreateUserRequest;
import io.bmatch.gateway.dto.LoginRequest;
import io.bmatch.gateway.model.User;
import io.bmatch.gateway.services.JwtService;
import io.bmatch.gateway.services.UserService;
import reactor.core.publisher.Mono;

import java.security.Principal;
import java.time.Duration;

@RestController
@Validated
@RequestMapping("/api/user")
public class UserController {
    static final int LOGIN_LIMIT = 10;
    static final Duration LOGIN_WINDOW = Duration.ofMinutes(1);
    static final int CREATE_LIMIT = 5;
    static final Duration CREATE_WINDOW = Duration.ofMinutes(10);

    private final UserService userService;
    private final JwtService jwtService;
    private final RedisUserService redisUserService;
    private final RateLimitService rateLimitService;
    private final RefreshTokenService refreshTokenService;
    private final AccountMailService accountMailService;
    private final SessionEventService sessionEvents;
    private final boolean production;
    private final Duration accessTokenTtl;
    private final Duration refreshTokenTtl;

    public UserController(UserService userService, JwtService jwtService, RedisUserService redisUserService,
                          RateLimitService rateLimitService, RefreshTokenService refreshTokenService,
                          AccountMailService accountMailService, SessionEventService sessionEvents,
                          @Value("${bmatch.isProduction}") boolean production,
                          @Value("${bmatch.accessTokenMinutes:15}") long accessTokenMinutes,
                          @Value("${bmatch.refreshTokenDays:7}") long refreshTokenDays) {
        this.userService = userService;
        this.jwtService = jwtService;
        this.redisUserService = redisUserService;
        this.rateLimitService = rateLimitService;
        this.refreshTokenService = refreshTokenService;
        this.accountMailService = accountMailService;
        this.sessionEvents = sessionEvents;
        this.production = production;
        this.accessTokenTtl = Duration.ofMinutes(accessTokenMinutes);
        this.refreshTokenTtl = Duration.ofDays(refreshTokenDays);
    }

    @PostMapping("/create")
    public Mono<ResponseEntity<ApiResponse>> createUser(@Valid @RequestBody Mono<CreateUserRequest> createUserRequestMono,
                                                        ServerHttpRequest request) {
        return rateLimitService.isAllowed(request, "create", CREATE_LIMIT, CREATE_WINDOW)
                .flatMap(allowed -> allowed ? createUser(createUserRequestMono) : Mono.just(tooManyRequests()));
    }

    @PostMapping("/login")
    public Mono<ResponseEntity<ApiResponse>> login(@Valid @RequestBody Mono<LoginRequest> loginRequestMono,
                                                   ServerHttpRequest request, ServerHttpResponse response) {
        return loginRequestMono.flatMap(loginRequest -> {
            String email = loginRequest.getEmail();
            return rateLimitService.isAllowed(request, "login", LOGIN_LIMIT, LOGIN_WINDOW)
                    .flatMap(ipAllowed -> ipAllowed
                            ? rateLimitService.isAllowedForEmail("login", email,
                                    RateLimitService.EMAIL_LOGIN_LIMIT, RateLimitService.EMAIL_LOGIN_WINDOW)
                            : Mono.just(false))
                    .flatMap(allowed -> allowed
                            ? login(loginRequest, response)
                            : Mono.just(tooManyRequests()));
        });
    }

    // Signs out this browser, ends its refresh token and closes any socket it still has open.
    @PostMapping("/logout")
    public Mono<ResponseEntity<ApiResponse>> logout(ServerHttpRequest request, ServerHttpResponse response) {
        HttpCookie refresh = request.getCookies().getFirst(AuthCookies.REFRESH);
        Mono<Void> revoke = refresh == null ? Mono.empty()
                : refreshTokenService.consume(refresh.getValue())
                .flatMap(token -> sessionEvents.signedOut(Long.parseLong(token.userId())))
                .then();
        return revoke
                .then(AuthCookies.set(response, AuthCookies.clearAccess(production), AuthCookies.clearRefresh(production),
                        AuthCookies.clearHasSession(production)))
                .thenReturn(ResponseEntity.ok(new ApiResponse("Signed out", HttpStatus.OK.value())));
    }

    // Exchanges a valid refresh cookie for a new access cookie. Tokens rotate on every use.
    @PostMapping("/refresh")
    public Mono<ResponseEntity<ApiResponse>> refresh(ServerHttpRequest request, ServerHttpResponse response) {
        HttpCookie cookie = request.getCookies().getFirst(AuthCookies.REFRESH);
        if (cookie == null || cookie.getValue().isBlank()) {
            return Mono.just(unauthorized(response));
        }
        return refreshTokenService.rotate(cookie.getValue())
                .flatMap(rotation -> userService.findUserById(rotation.userId())
                        .flatMap(user -> user.isEnabled() && user.isAccountNonLocked()
                                && tokenVersionOf(user) == rotation.tokenVersion()
                                ? startSession(user, response, "Token refreshed", rotation.token())
                                : Mono.just(unauthorized(response))))
                .switchIfEmpty(Mono.defer(() -> Mono.just(unauthorized(response))))
                .onErrorResume(error -> Mono.just(unauthorized(response)));
    }

    private Mono<ResponseEntity<ApiResponse>> createUser(Mono<CreateUserRequest> createUserRequestMono) {
        return createUserRequestMono.flatMap(createUserRequest -> {
            String username = createUserRequest.getUsername();
            String password = createUserRequest.getPassword();
            String email = createUserRequest.getEmail();

            return userService.createUser(username, password, email)
                    // A failed confirmation mail must not undo the registration.
                    .flatMap(user -> accountMailService.sendConfirmation(user).onErrorResume(error -> Mono.empty())
                            .thenReturn(user))
                    .thenReturn(ResponseEntity.ok(new ApiResponse("User created successfully", HttpStatus.OK.value())));
        }).onErrorResume(UserAlreadyExistsException.class, error ->
                Mono.just(ResponseEntity.status(HttpStatus.CONFLICT)
                        .body(new ApiResponse(error.getMessage(), HttpStatus.CONFLICT.value()))))
          .onErrorResume(error -> error instanceof ServerWebInputException || error instanceof ValidationException,
                error -> Mono.just(ResponseEntity.badRequest()
                        .body(new ApiResponse("Invalid registration data", HttpStatus.BAD_REQUEST.value()))));
    }

    private Mono<ResponseEntity<ApiResponse>> login(LoginRequest loginRequest, ServerHttpResponse response) {
        String password = loginRequest.getPassword();
        String email = loginRequest.getEmail();

        return userService.validateUserByEmailAndPassword(email, password).flatMap(userDetails ->
                        startSession((User) userDetails, response, "Signed in"))
                .onErrorResume(BadCredentialsException.class, error ->
                        Mono.just(ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                                .body(new ApiResponse(error.getMessage(), HttpStatus.UNAUTHORIZED.value()))));
    }

    private Mono<ResponseEntity<ApiResponse>> startSession(User user, ServerHttpResponse response, String message) {
        return startSession(user, response, message, null);
    }

    private Mono<ResponseEntity<ApiResponse>> startSession(User user, ServerHttpResponse response, String message,
                                                           String rotatedRefreshToken) {
        String userId = String.valueOf(user.getId());
        int version = tokenVersionOf(user);
        String access = jwtService.generateToken(userId, version);
        Mono<String> refresh = rotatedRefreshToken == null
                ? refreshTokenService.issue(userId, version)
                : Mono.just(rotatedRefreshToken);

        return refresh.flatMap(token ->
                AuthCookies.set(response,
                                AuthCookies.access(access, production, accessTokenTtl),
                                AuthCookies.refresh(token, production, refreshTokenTtl),
                                AuthCookies.hasSession(production, refreshTokenTtl))
                        .thenReturn(ResponseEntity.ok(new ApiResponse(access, HttpStatus.OK.value()))));
    }

    private static int tokenVersionOf(User user) {
        return user.getTokenVersion() == null ? 0 : user.getTokenVersion();
    }

    /*
    Test auth
     */

    @GetMapping("/profile")
    public Mono<ResponseEntity<UserProfile>> getProfile(Principal principal) {
        if (principal == null) {
            return Mono.just(ResponseEntity.notFound().build());
        }

        return redisUserService.findUserById(principal.getName())
                .map(ResponseEntity::ok)
                .switchIfEmpty(Mono.just(ResponseEntity.notFound().build()));
    }

    @PutMapping("/profile")
    public Mono<ResponseEntity<?>> updateProfile(Principal principal, @Valid @RequestBody Mono<UpdateProfileRequest> requestMono) {
        if (principal == null) {
            return Mono.just(ResponseEntity.status(HttpStatus.UNAUTHORIZED).build());
        }
        return requestMono
                .flatMap(request -> userService.updateProfile(principal.getName(), request))
                .flatMap(user -> redisUserService.evict(user.getId()).thenReturn(user))
                .<ResponseEntity<?>>map(user -> ResponseEntity.ok(UserProfile.ofUser(user)))
                .onErrorResume(UserAlreadyExistsException.class, error ->
                        Mono.just(ResponseEntity.status(HttpStatus.CONFLICT)
                                .body(new ApiResponse(error.getMessage(), HttpStatus.CONFLICT.value()))))
                .onErrorResume(error -> error instanceof ServerWebInputException || error instanceof ValidationException,
                        error -> Mono.just(ResponseEntity.badRequest()
                                .body(new ApiResponse("Invalid profile data", HttpStatus.BAD_REQUEST.value()))));
    }

    @PutMapping("/password")
    public Mono<ResponseEntity<ApiResponse>> changePassword(Principal principal, @Valid @RequestBody Mono<ChangePasswordRequest> requestMono,
                                                            ServerHttpResponse response) {
        if (principal == null) {
            return Mono.just(ResponseEntity.status(HttpStatus.UNAUTHORIZED).build());
        }
        return requestMono
                .flatMap(request -> userService.changePassword(principal.getName(), request.getCurrentPassword(), request.getNewPassword()))
                .flatMap(user -> refreshTokenService.revokeAll(String.valueOf(user.getId()))
                        .then(sessionEvents.passwordChanged(user.getId()))
                        .then(startSession(user, response, "Password changed")))
                .onErrorResume(BadCredentialsException.class, error ->
                        Mono.just(ResponseEntity.badRequest()
                                .body(new ApiResponse(error.getMessage(), HttpStatus.BAD_REQUEST.value()))))
                .onErrorResume(ServerWebInputException.class, error ->
                        Mono.just(ResponseEntity.badRequest()
                                .body(new ApiResponse("The new password must be 6-72 characters", HttpStatus.BAD_REQUEST.value()))));
    }

    private static ResponseEntity<ApiResponse> tooManyRequests() {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .body(new ApiResponse("Too many requests, try again later", HttpStatus.TOO_MANY_REQUESTS.value()));
    }

    private ResponseEntity<ApiResponse> unauthorized(ServerHttpResponse response) {
        AuthCookies.set(response, AuthCookies.clearAccess(production), AuthCookies.clearRefresh(production),
                AuthCookies.clearHasSession(production)).subscribe();
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .body(new ApiResponse("Session expired, sign in again", HttpStatus.UNAUTHORIZED.value()));
    }

    // Shareable profile page: readable without signing in.
    @GetMapping("/public/{id:\\d+}")
    public Mono<ResponseEntity<PublicProfile>> getPublicProfile(@PathVariable String id) {
        return redisUserService.findUserById(id)
                .map(profile -> ResponseEntity.ok(PublicProfile.of(profile)))
                .onErrorResume(UsernameNotFoundException.class, error -> Mono.just(ResponseEntity.notFound().build()))
                .switchIfEmpty(Mono.just(ResponseEntity.notFound().build()));
    }

}
