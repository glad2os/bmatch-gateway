package io.bmatch.gateway.configuration;

import io.bmatch.gateway.components.AuthenticationManager;
import io.bmatch.gateway.components.SecurityContextRepository;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.reactive.EnableWebFluxSecurity;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.web.server.SecurityWebFilterChain;
import io.bmatch.gateway.enums.PermissionLevel;
import reactor.core.publisher.Mono;

@EnableWebFluxSecurity
@Configuration
public class SecurityConfiguration {

    private final SecurityContextRepository securityContextRepository;
    private final AuthenticationManager authenticationManager;


    public SecurityConfiguration(SecurityContextRepository securityContextRepository, AuthenticationManager authenticationManager) {
        this.securityContextRepository = securityContextRepository;
        this.authenticationManager = authenticationManager;
    }

    @Bean
    public SecurityWebFilterChain securityWebFilterChain(ServerHttpSecurity http) {
        return http
                .csrf(ServerHttpSecurity.CsrfSpec::disable)
                .exceptionHandling(e -> e
                        .authenticationEntryPoint((swe, e1) -> Mono.fromRunnable(() -> {
                            swe.getResponse().setStatusCode(HttpStatus.UNAUTHORIZED);
                        }))
                        .accessDeniedHandler((swe, e1) -> Mono.fromRunnable(() -> {
                            swe.getResponse().setStatusCode(HttpStatus.FORBIDDEN);
                        })))
                .securityContextRepository(securityContextRepository)
                .authenticationManager(authenticationManager)

                .authorizeExchange(ae -> ae
                        // CORS preflights carry no Authorization header; CorsWebFilter answers them after security.
                        .pathMatchers(HttpMethod.OPTIONS, "/**").permitAll()
                        .pathMatchers("/api/admin/**").hasAuthority(PermissionLevel.ADMINISTRATOR.getPermission())
                        .pathMatchers("/api/user/create").permitAll()
                        .pathMatchers("/api/user/login").permitAll()
                        .pathMatchers("/api/user/refresh").permitAll()
                        .pathMatchers("/api/user/logout").permitAll()
                        .pathMatchers("/api/user/password/forgot", "/api/user/password/reset").permitAll()
                        .pathMatchers("/api/user/email/confirm").permitAll()
                        // GET returns 404 when signed out; PUT (editing) needs a signed-in user.
                        .pathMatchers(HttpMethod.GET, "/api/user/profile").permitAll()
                        .pathMatchers(HttpMethod.GET, "/api/user/public/**").permitAll()
                        .pathMatchers(HttpMethod.GET, "/api/user/leaderboard").permitAll()
                        .pathMatchers("/api/user/**").hasAnyAuthority(PermissionLevel.PLAYER.getPermission(),
                                PermissionLevel.PREMIUM.getPermission(), PermissionLevel.ADMINISTRATOR.getPermission())
                        .pathMatchers("/actuator/health", "/actuator/metrics/**", "/actuator/prometheus").permitAll()
                        .anyExchange().authenticated())
                .build();
    }

}
