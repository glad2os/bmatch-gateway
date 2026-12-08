package io.bmatch.gateway.components;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.jsonwebtoken.Claims;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpCookie;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextImpl;
import org.springframework.security.web.server.context.ServerSecurityContextRepository;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import io.bmatch.gateway.configuration.GlobalExceptionHandler;
import io.bmatch.gateway.helpers.auth.AuthCookies;
import io.bmatch.gateway.services.JwtService;
import io.bmatch.gateway.services.UserService;
import reactor.core.publisher.Mono;

import java.util.List;


@Component
public class SecurityContextRepository implements ServerSecurityContextRepository {

    private final AuthenticationManager authenticationManager;
    private final UserService userService;
    private final JwtService jwtService;


    public SecurityContextRepository(AuthenticationManager authenticationManager, UserService userService, JwtService jwtService) {
        this.authenticationManager = authenticationManager;
        this.userService = userService;
        this.jwtService = jwtService;
    }

    private static final String BEARER = "Bearer ";
    private static final String STALE_TOKEN = "Token has been revoked";
    // These work without (or despite) an existing session; an expired access cookie must not
    // stop a refresh or a new login.
    private static final List<String> SESSIONLESS_PATHS = List.of(
            "/api/user/refresh", "/api/user/logout", "/api/user/login", "/api/user/create");

    @Override
    public Mono<Void> save(ServerWebExchange swe, SecurityContext sc) {
        return Mono.empty();
    }

    @Override
    public Mono<SecurityContext> load(ServerWebExchange exchange) {
        String authToken = tokenOf(exchange.getRequest());
        if (authToken == null) {
            return Mono.empty();
        }

        String path = exchange.getRequest().getPath().value();
        boolean sessionless = SESSIONLESS_PATHS.contains(path);

        try {
            Mono<SecurityContext> context = authenticate(authToken);
            return sessionless
                    ? context.onErrorResume(e -> Mono.empty())
                    : context.onErrorResume(e -> Mono.error(new AuthenticationException(e.getMessage()) {
                    }));
        } catch (RuntimeException e) {
            if (sessionless) return Mono.empty();
            try {
                return unauthorizedResponse(exchange, e.getMessage());
            } catch (JsonProcessingException ex) {
                throw new RuntimeException(ex);
            }
        }
    }

    private Mono<SecurityContext> authenticate(String authToken) {
        Claims claimsFromToken = jwtService.getClaimsFromToken(authToken);
        String userId = claimsFromToken.getSubject();

        return userService.findUserById(userId).flatMap(user -> {
            if (jwtService.getTokenVersion(claimsFromToken) != tokenVersionOf(user)) {
                return Mono.error(new AuthenticationException(STALE_TOKEN) {
                });
            }
            Authentication auth = new UsernamePasswordAuthenticationToken(user.getId(), null, user.getAuthorities());
            return this.authenticationManager.authenticate(auth).map(SecurityContextImpl::new).cast(SecurityContext.class);
        });
    }

    // The HttpOnly cookie is the normal source; the Authorization header is kept for
    // non-browser clients and for tokens handed out before the cookie change.
    private static String tokenOf(ServerHttpRequest request) {
        String authHeader = request.getHeaders().getFirst(HttpHeaders.AUTHORIZATION);
        if (authHeader != null && authHeader.startsWith(BEARER)) {
            return authHeader.substring(BEARER.length());
        }
        HttpCookie cookie = request.getCookies().getFirst(AuthCookies.ACCESS);
        return cookie == null || cookie.getValue().isBlank() ? null : cookie.getValue();
    }

    private static int tokenVersionOf(io.bmatch.gateway.model.User user) {
        return user.getTokenVersion() == null ? 0 : user.getTokenVersion();
    }

    private <T> Mono<T> unauthorizedResponse(ServerWebExchange swe, String msg) throws JsonProcessingException {
        ObjectMapper objectMapper = new ObjectMapper();
        ServerHttpResponse response = swe.getResponse();
        response.setStatusCode(HttpStatus.UNAUTHORIZED);
        response.getHeaders().add("Content-Type", "application/json");
        GlobalExceptionHandler.ErrorResponse errorResponse = new GlobalExceptionHandler.ErrorResponse(msg);

        try {
            byte[] data = objectMapper.writeValueAsBytes(errorResponse);
            DataBuffer buffer = response.bufferFactory().wrap(data);
            return response.writeWith(Mono.just(buffer)).then(Mono.empty());
        } catch (JsonProcessingException e) {
            System.out.println("Error serializing errorResponse: " + e.getMessage());
            e.printStackTrace();
            throw e;
        }
    }

}
