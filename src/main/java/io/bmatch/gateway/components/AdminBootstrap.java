package io.bmatch.gateway.components;

import io.bmatch.gateway.enums.PermissionLevel;
import io.bmatch.gateway.model.User;
import io.bmatch.gateway.repository.UserRepository;
import io.bmatch.gateway.services.RedisUserService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

/**
 * Promotes one existing verified account to administrator at startup, so a fresh installation can
 * be administered without manual SQL. The account must be registered and its email confirmed;
 * without BOOTSTRAP_ADMIN_EMAIL this does nothing.
 */
@Component
public class AdminBootstrap {

    private static final Logger log = LoggerFactory.getLogger(AdminBootstrap.class);

    private final UserRepository userRepository;
    private final RedisUserService redisUserService;
    private final String email;

    public AdminBootstrap(UserRepository userRepository, RedisUserService redisUserService,
                          @Value("${bmatch.bootstrapAdminEmail:}") String email) {
        this.userRepository = userRepository;
        this.redisUserService = redisUserService;
        this.email = email;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void onApplicationReady() {
        promote().subscribe(
                user -> log.info("Promoted user {} to administrator", user.getUsername()),
                error -> log.error("Could not promote the bootstrap administrator: {}", error.getMessage()));
    }

    // Package-private for the test: nothing is promoted unless the address is proven.
    Mono<User> promote() {
        if (email == null || email.isBlank()) return Mono.empty();
        return userRepository.findByEmail(email.trim().toLowerCase()).cast(User.class)
                .flatMap(user -> {
                    if (!user.isEmailVerified()) {
                        log.warn("BOOTSTRAP_ADMIN_EMAIL {} is not verified; refusing to promote {}",
                                email.trim(), user.getUsername());
                        return Mono.empty();
                    }
                    if (user.getRole() == PermissionLevel.ADMINISTRATOR) return Mono.just(user);
                    user.setRole(PermissionLevel.ADMINISTRATOR);
                    return userRepository.save(user)
                            .flatMap(saved -> redisUserService.evict(saved.getId()).thenReturn(saved));
                });
    }
}
