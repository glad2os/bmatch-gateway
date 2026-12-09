package io.bmatch.gateway.services;

import io.bmatch.gateway.dto.UserProfile;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Export and deletion of a player's own data. Deletion is a tombstone rather than a hard DELETE:
 * replays and running games refer to the user id, so the row loses every personal field, cannot be
 * used to sign in, and keeps the id for the anonymised game history.
 */
@Service
public class AccountDataService {

    static final String DELETED_USERNAME = "deleted_";
    static final String DELETED_EMAIL_DOMAIN = "@deleted.invalid";

    private final UserService userService;
    private final PasswordEncoder passwordEncoder;
    private final DatabaseClient databaseClient;
    private final RefreshTokenService refreshTokenService;
    private final RedisUserService redisUserService;
    private final SessionEventService sessionEvents;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public AccountDataService(UserService userService, PasswordEncoder passwordEncoder,
                              DatabaseClient databaseClient, RefreshTokenService refreshTokenService,
                              RedisUserService redisUserService, SessionEventService sessionEvents) {
        this.userService = userService;
        this.passwordEncoder = passwordEncoder;
        this.databaseClient = databaseClient;
        this.refreshTokenService = refreshTokenService;
        this.redisUserService = redisUserService;
        this.sessionEvents = sessionEvents;
    }

    public Mono<Map<String, Object>> export(long userId) {
        return userService.findUserById(String.valueOf(userId)).flatMap(user -> {
            Mono<List<Map<String, Object>>> analytics = databaseClient.sql("""
                            SELECT game_uuid, username, metrics, performance, mmr_before, mmr_delta,
                                   rated, model_version, computed_at, applied_at
                            FROM game_analytics WHERE player_id = $1 ORDER BY computed_at DESC
                            """)
                    .bind("$1", userId)
                    .map((row, meta) -> {
                        Map<String, Object> entry = new LinkedHashMap<>();
                        entry.put("gameUuid", row.get("game_uuid", String.class));
                        entry.put("username", row.get("username", String.class));
                        entry.put("metrics", row.get("metrics", String.class));
                        entry.put("performance", row.get("performance", Float.class));
                        entry.put("mmrBefore", row.get("mmr_before", Integer.class));
                        entry.put("mmrDelta", row.get("mmr_delta", Integer.class));
                        entry.put("rated", row.get("rated", Boolean.class));
                        entry.put("modelVersion", row.get("model_version", Integer.class));
                        entry.put("computedAt", row.get("computed_at", OffsetDateTime.class));
                        entry.put("appliedAt", row.get("applied_at", OffsetDateTime.class));
                        return entry;
                    })
                    .all().collectList();

            Mono<List<Map<String, Object>>> replays = databaseClient.sql("""
                            SELECT game_uuid, lobby_id, started_at, finished_at, players, board, events,
                                   summary, is_debug
                            FROM game_replays WHERE players @> $1::jsonb ORDER BY finished_at DESC
                            """)
                    .bind("$1", playerFilter(userId))
                    .map((row, meta) -> {
                        Map<String, Object> entry = new LinkedHashMap<>();
                        entry.put("gameUuid", row.get("game_uuid", String.class));
                        entry.put("lobbyId", row.get("lobby_id", String.class));
                        entry.put("startedAt", row.get("started_at", OffsetDateTime.class));
                        entry.put("finishedAt", row.get("finished_at", OffsetDateTime.class));
                        entry.put("players", ownPlayers(row.get("players", String.class), userId));
                        entry.put("board", row.get("board", String.class));
                        entry.put("events", ownEvents(row.get("events", String.class), userId));
                        entry.put("summary", ownSummary(row.get("summary", String.class), userId));
                        entry.put("debug", Boolean.TRUE.equals(row.get("is_debug", Boolean.class)));
                        return entry;
                    })
                    .all().collectList();

            return Mono.zip(analytics, replays).map(data -> {
                Map<String, Object> result = new LinkedHashMap<>();
                result.put("exportedAt", OffsetDateTime.now());
                result.put("profile", UserProfile.ofUser(user));
                result.put("analytics", data.getT1());
                result.put("replays", data.getT2());
                return result;
            });
        });
    }

    public Mono<Void> delete(long userId, String password) {
        return userService.findUserById(String.valueOf(userId)).flatMap(user -> {
            if (!passwordEncoder.matches(password, user.getPassword())) {
                return Mono.error(new BadCredentialsException("Current password is incorrect"));
            }
            String tombstone = DELETED_USERNAME + userId + "_" + UUID.randomUUID().toString().substring(0, 8);
            String unusablePassword = passwordEncoder.encode(UUID.randomUUID().toString());
            return anonymiseReplays(userId)
                    .then(anonymiseChatEvents(userId))
                    .then(anonymiseAnalytics(userId))
                    .then(databaseClient.sql("""
                                    UPDATE users SET username = $2, email = $3, password = $4,
                                        first_name = NULL, last_name = NULL, birthday = NULL,
                                        links = NULL, background = NULL, tag = NULL,
                                        is_enabled = false, is_account_non_locked = false,
                                        email_verified = false, status = 'REGISTERED',
                                        token_version = COALESCE(token_version, 0) + 1
                                    WHERE id = $1
                                    """)
                            .bind("$1", userId)
                            .bind("$2", tombstone)
                            .bind("$3", tombstone + DELETED_EMAIL_DOMAIN)
                            .bind("$4", unusablePassword)
                            .fetch().rowsUpdated())
                    .then(refreshTokenService.revokeAll(String.valueOf(userId)))
                    .then(redisUserService.evict(userId))
                    .then(sessionEvents.deleted(userId))
                    .then();
        });
    }

    private Mono<Long> anonymiseReplays(long userId) {
        return databaseClient.sql("""
                        UPDATE game_replays SET players = (
                            SELECT jsonb_agg(CASE
                                WHEN player->>'type' = 'Player' AND (player->>'id')::int = $1
                                    THEN jsonb_set(player, '{username}', '"Deleted player"')
                                ELSE player END)
                            FROM jsonb_array_elements(players) AS player)
                        WHERE players @> $2::jsonb
                        """)
                .bind("$1", userId)
                .bind("$2", playerFilter(userId))
                .fetch().rowsUpdated();
    }

    private Mono<Long> anonymiseAnalytics(long userId) {
        return databaseClient.sql("UPDATE game_analytics SET username = 'Deleted player' WHERE player_id = $1")
                .bind("$1", userId)
                .fetch().rowsUpdated();
    }

    // Chat is part of the event log. The player's own messages are erased too; other people's text
    // and names are not personal data of the account being deleted.
    private Mono<Long> anonymiseChatEvents(long userId) {
        return databaseClient.sql("""
                        UPDATE game_replays SET events = (
                            SELECT jsonb_agg(CASE
                                WHEN event->>'type' = 'chat'
                                    AND (event->'player'->>'id')::int = $1
                                    THEN jsonb_set(event, '{message}', '"[deleted]"')
                                ELSE event END)
                            FROM jsonb_array_elements(events) AS event)
                        WHERE players @> $2::jsonb
                        """)
                .bind("$1", userId)
                .bind("$2", playerFilter(userId))
                .fetch().rowsUpdated();
    }

    // A data export must not disclose other players' names or chat. Keep the account's own seat,
    // its own events (including its chat), the game end, and its own part of the summary.
    private String ownPlayers(String json, long userId) {
        try {
            JsonNode players = objectMapper.readTree(json == null ? "[]" : json);
            ArrayNode own = objectMapper.createArrayNode();
            for (JsonNode player : players) {
                if ("Player".equals(player.path("type").asText()) && player.path("id").asLong() == userId) {
                    own.add(player);
                }
            }
            return own.toString();
        } catch (Exception error) {
            return "[]";
        }
    }

    private String ownEvents(String json, long userId) {
        try {
            JsonNode events = objectMapper.readTree(json == null ? "[]" : json);
            ArrayNode own = objectMapper.createArrayNode();
            for (JsonNode event : events) {
                JsonNode player = event.path("player");
                boolean ownPlayer = "Player".equals(player.path("type").asText())
                        && player.path("id").asLong() == userId;
                if (ownPlayer || "end".equals(event.path("type").asText())) own.add(event);
            }
            return own.toString();
        } catch (Exception error) {
            return "[]";
        }
    }

    private String ownSummary(String json, long userId) {
        try {
            JsonNode root = objectMapper.readTree(json == null ? "{}" : json);
            if (!(root instanceof com.fasterxml.jackson.databind.node.ObjectNode summary)) return "{}";
            com.fasterxml.jackson.databind.node.ObjectNode copy = summary.deepCopy();
            ArrayNode pairs = objectMapper.createArrayNode();
            for (JsonNode pair : root.path("pairs")) {
                if (pair.path("player").path("id").asLong() == userId) pairs.add(pair);
            }
            ArrayNode winners = objectMapper.createArrayNode();
            for (JsonNode winner : root.path("winners")) {
                if ("Player".equals(winner.path("type").asText()) && winner.path("id").asLong() == userId) {
                    winners.add(winner);
                }
            }
            copy.set("pairs", pairs);
            copy.set("winners", winners);
            return copy.toString();
        } catch (Exception error) {
            return "{}";
        }
    }

    private static String playerFilter(long id) {
        return "[{\"type\":\"Player\",\"id\":" + id + "}]";
    }
}
