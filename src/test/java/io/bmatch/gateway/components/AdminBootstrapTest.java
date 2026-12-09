package io.bmatch.gateway.components;

import io.bmatch.gateway.enums.PermissionLevel;
import io.bmatch.gateway.model.User;
import io.bmatch.gateway.repository.UserRepository;
import io.bmatch.gateway.services.RedisUserService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.*;

class AdminBootstrapTest {

    private UserRepository users;
    private RedisUserService cache;
    private AdminBootstrap bootstrap;

    @BeforeEach
    void setUp() {
        users = mock(UserRepository.class);
        cache = mock(RedisUserService.class);
        bootstrap = new AdminBootstrap(users, cache, "admin@example.com");
    }

    private static User user(boolean verified) {
        User user = new User();
        user.setId(7L);
        user.setUsername("admin");
        user.setEmail("admin@example.com");
        user.setRole(PermissionLevel.PLAYER);
        user.setEmailVerified(verified);
        return user;
    }

    @Test
    void promotesOnlyAVerifiedAddress() {
        User verified = user(true);
        when(users.findByEmail("admin@example.com")).thenReturn(Mono.just(verified));
        when(users.save(verified)).thenReturn(Mono.just(verified));
        when(cache.evict(7L)).thenReturn(Mono.empty());

        assertEquals(PermissionLevel.ADMINISTRATOR, bootstrap.promote().block().getRole());
        verify(users).save(verified);
        verify(cache).evict(7L);
    }

    @Test
    void refusesAnUnverifiedAddress() {
        User unverified = user(false);
        when(users.findByEmail("admin@example.com")).thenReturn(Mono.just(unverified));

        assertNull(bootstrap.promote().block());
        verify(users, never()).save(any());
        verifyNoInteractions(cache);
    }
}
