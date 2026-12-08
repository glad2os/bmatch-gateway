package io.bmatch.gateway;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webtestclient.autoconfigure.AutoConfigureWebTestClient;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.boot.test.web.server.LocalManagementPort;
import org.springframework.web.reactive.function.client.WebClient;

// A real server: CORS preflights are checked the way a browser sends them.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {"spring.flyway.enabled=false", "management.server.port=0"})
@AutoConfigureWebTestClient
class ApplicationTests {

    @Autowired
    private WebTestClient client;

    @LocalManagementPort
    private int managementPort;

    @Test
    void contextLoads() {
    }

    @Test
    void corsPreflightsPassSecurityForAuthenticatedEndpoints() {
        for (String path : new String[]{"/api/user/profile", "/api/user/password"}) {
            client.options().uri(path)
                    .header("Origin", "http://localhost:5173")
                    .header("Access-Control-Request-Method", HttpMethod.PUT.name())
                    .header("Access-Control-Request-Headers", "authorization,content-type")
                    .exchange()
                    .expectStatus().isOk()
                    .expectHeader().valueEquals("Access-Control-Allow-Origin", "http://localhost:5173");
        }
    }

    @Test
    void exposesPrometheusMetricsOnTheManagementPort() {
        String body = WebClient.create("http://localhost:" + managementPort)
                .get().uri("/actuator/prometheus").retrieve().bodyToMono(String.class).block();
        if (body == null || !body.contains("jvm_memory_used_bytes")) throw new AssertionError(body);
    }

    @Test
    void editingTheProfileRequiresSigningIn() {
        client.put().uri("/api/user/profile").bodyValue("{}").exchange().expectStatus().isUnauthorized();
    }
}
