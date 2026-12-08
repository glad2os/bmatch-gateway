package io.bmatch.gateway.controller;

import org.springframework.http.ResponseEntity;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Mono;

import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

// Saved games: a short history per player and the full event log for the replay viewer.
@RestController
@RequestMapping("/api/user")
public class ReplayController {

    private static final int HISTORY_LIMIT = 20;
    private static final String HISTORY = """
            SELECT game_uuid, finished_at, summary, is_debug FROM game_replays
            WHERE players @> $1::jsonb
            ORDER BY finished_at DESC
            LIMIT $2
            """;
    private static final String REPLAY = """
            SELECT game_uuid, lobby_id, started_at, finished_at, players, board, events, summary, is_debug
            FROM game_replays WHERE game_uuid = $1::uuid AND players @> $2::jsonb
            """;

    private final DatabaseClient databaseClient;

    public ReplayController(DatabaseClient databaseClient) {
        this.databaseClient = databaseClient;
    }

    public record HistoryEntry(String gameUuid, OffsetDateTime finishedAt, String summary, boolean debug) {
    }

    @GetMapping("/public/{id:\\d+}/replays")
    public Mono<ResponseEntity<Map<String, Object>>> history(@PathVariable long id) {
        return databaseClient.sql(HISTORY)
                .bind("$1", playerFilter(id))
                .bind("$2", HISTORY_LIMIT)
                .map((row, meta) -> new HistoryEntry(row.get("game_uuid", String.class),
                        row.get("finished_at", OffsetDateTime.class), row.get("summary", String.class),
                        Boolean.TRUE.equals(row.get("is_debug", Boolean.class))))
                .all()
                .collectList()
                .map(entries -> ResponseEntity.ok(Map.of("games", entries)));
    }

    @GetMapping("/replay/{uuid}")
    public Mono<ResponseEntity<Map<String, Object>>> replay(@PathVariable String uuid,
                                                           java.security.Principal principal) {
        if (principal == null) return Mono.just(ResponseEntity.status(401).build());
        return databaseClient.sql(REPLAY)
                .bind("$1", uuid)
                .bind("$2", playerFilter(Long.parseLong(principal.getName())))
                .map((row, meta) -> {
                    Map<String, Object> replay = new LinkedHashMap<>();
                    replay.put("gameUuid", row.get("game_uuid", String.class));
                    replay.put("lobbyId", row.get("lobby_id", String.class));
                    replay.put("startedAt", row.get("started_at", OffsetDateTime.class));
                    replay.put("finishedAt", row.get("finished_at", OffsetDateTime.class));
                    replay.put("players", row.get("players", String.class));
                    replay.put("board", row.get("board", String.class));
                    replay.put("events", row.get("events", String.class));
                    replay.put("summary", row.get("summary", String.class));
                    replay.put("debug", Boolean.TRUE.equals(row.get("is_debug", Boolean.class)));
                    return replay;
                })
                .one()
                .map(ResponseEntity::ok)
                .defaultIfEmpty(ResponseEntity.notFound().build());
    }

    private static String playerFilter(long id) {
        return "[{\"type\":\"Player\",\"id\":" + id + "}]";
    }
}
