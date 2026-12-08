package io.bmatch.gateway.controller;

import io.bmatch.gateway.dto.ApiResponse;
import io.bmatch.gateway.services.AdminService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.Map;

// /api/admin/** is restricted to the administrator role in SecurityConfiguration.
@RestController
@RequestMapping("/api/admin")
public class AdminController {

    private final AdminService adminService;

    public AdminController(AdminService adminService) {
        this.adminService = adminService;
    }

    public record MmrRequest(int mmr) {
    }

    public record BanRequest(boolean banned) {
    }

    @GetMapping("/games")
    public Mono<Map<String, List<String>>> activeGames() {
        return adminService.activeGames().map(games -> Map.of("games", games));
    }

    @PostMapping("/users/{id}/mmr")
    public Mono<ResponseEntity<ApiResponse>> resetMmr(@PathVariable long id, @RequestBody MmrRequest request) {
        return adminService.setMmr(id, request.mmr())
                .map(ignored -> ResponseEntity.ok(new ApiResponse("MMR updated", 200)))
                .defaultIfEmpty(ResponseEntity.notFound().build());
    }

    @PostMapping("/users/{id}/ban")
    public Mono<ResponseEntity<ApiResponse>> ban(@PathVariable long id, @RequestBody BanRequest request) {
        return adminService.setBanned(id, request.banned())
                .map(ignored -> ResponseEntity.ok(new ApiResponse(request.banned() ? "Banned" : "Unbanned", 200)))
                .defaultIfEmpty(ResponseEntity.notFound().build());
    }
}
