package io.bmatch.gateway.services;

import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

/**
 * Tells the game server that a session is no longer valid. The gateway and gameserver share only
 * Redis, so a small pub/sub message closes already authenticated sockets after a ban, logout or
 * password change instead of leaving them connected until the client goes away.
 */
@Service
public class SessionEventService {

    public static final String CHANNEL = "user.events";

    private final ReactiveStringRedisTemplate redis;

    public SessionEventService(ReactiveStringRedisTemplate redis) {
        this.redis = redis;
    }

    public Mono<Void> banned(long userId) {
        return publish("banned", userId);
    }

    public Mono<Void> signedOut(long userId) {
        return publish("signedOut", userId);
    }

    public Mono<Void> passwordChanged(long userId) {
        return publish("passwordChanged", userId);
    }

    public Mono<Void> deleted(long userId) {
        return publish("accountDeleted", userId);
    }

    private Mono<Void> publish(String type, long userId) {
        // The id is numeric, so it needs no JSON escaping; type names are internal constants.
        return redis.convertAndSend(CHANNEL, "{\"type\":\"" + type + "\",\"userId\":" + userId + "}").then();
    }
}
