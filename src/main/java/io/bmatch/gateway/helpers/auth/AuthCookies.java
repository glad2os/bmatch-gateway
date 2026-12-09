package io.bmatch.gateway.helpers.auth;

import org.springframework.http.ResponseCookie;
import org.springframework.http.server.reactive.ServerHttpResponse;
import reactor.core.publisher.Mono;

import java.time.Duration;

/**
 * The JWT lives in HttpOnly cookies so page scripts (and therefore XSS) cannot read it.
 * The short-lived access cookie is sent to the whole site; the refresh cookie only to
 * the auth endpoints. SameSite=Lax plus the CORS origin allowlist blocks CSRF.
 */
public final class AuthCookies {

    public static final String ACCESS = "token";
    public static final String REFRESH = "refresh_token";
    // Readable by page scripts (no secret): the frontend uses it to skip a refresh when nobody is
    // signed in. The JWT itself stays HttpOnly.
    public static final String HAS_SESSION = "has_session";

    private AuthCookies() {
    }

    public static ResponseCookie access(String token, boolean secure, Duration maxAge) {
        return build(ACCESS, token, secure, maxAge, "/", true);
    }

    public static ResponseCookie refresh(String token, boolean secure, Duration maxAge) {
        return build(REFRESH, token, secure, maxAge, "/api/user", true);
    }

    public static ResponseCookie hasSession(boolean secure, Duration maxAge) {
        return build(HAS_SESSION, "1", secure, maxAge, "/", false);
    }

    public static ResponseCookie clearAccess(boolean secure) {
        return access("", secure, Duration.ZERO);
    }

    public static ResponseCookie clearRefresh(boolean secure) {
        return refresh("", secure, Duration.ZERO);
    }

    public static ResponseCookie clearHasSession(boolean secure) {
        return hasSession(secure, Duration.ZERO);
    }

    public static Mono<Void> set(ServerHttpResponse response, ResponseCookie... cookies) {
        for (ResponseCookie cookie : cookies) {
            response.addCookie(cookie);
        }
        return Mono.empty();
    }

    private static ResponseCookie build(String name, String value, boolean secure, Duration maxAge,
                                        String path, boolean httpOnly) {
        return ResponseCookie.from(name, value)
                .httpOnly(httpOnly)
                .secure(secure)
                .sameSite("Lax")
                .path(path)
                .maxAge(maxAge)
                .build();
    }
}
