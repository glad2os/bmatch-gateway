package io.bmatch.gateway.controller;

import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;

@RestController
public class LeaderboardController {

    private static final int MAX_LIMIT = 100;
    private static final String TOP = """
            SELECT id, username, mmr, background FROM users
            WHERE is_enabled AND is_account_non_locked AND mmr IS NOT NULL
            ORDER BY mmr DESC, username
            LIMIT $1
            """;

    private final DatabaseClient databaseClient;

    public LeaderboardController(DatabaseClient databaseClient) {
        this.databaseClient = databaseClient;
    }

    public record Entry(long id, String username, int mmr, String background) {
    }

    @GetMapping("/api/user/leaderboard")
    public Flux<Entry> leaderboard(@RequestParam(defaultValue = "50") int limit) {
        int size = Math.max(1, Math.min(limit, MAX_LIMIT));
        return databaseClient.sql(TOP)
                .bind("$1", size)
                .map((row, meta) -> new Entry(row.get("id", Long.class), row.get("username", String.class),
                        row.get("mmr", Integer.class), row.get("background", String.class)))
                .all();
    }
}
