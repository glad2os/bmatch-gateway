package io.bmatch.gateway.configuration;

import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * Refuses to start in production with the development secrets baked into
 * application.properties: anyone can forge a JWT signed with them.
 */
@Component
public class ProductionSecretsValidator implements InitializingBean {

    static final String DEFAULT_JWT_TOKEN = "YourSecretKeyShouldBeVerySecureAndNotPublic";
    static final String DEFAULT_DB_PASSWORD = "newpassword";

    private final boolean production;
    private final String jwtToken;
    private final String dbPassword;

    public ProductionSecretsValidator(@Value("${bmatch.isProduction}") boolean production,
                                      @Value("${bmatch.JWTToken}") String jwtToken,
                                      @Value("${spring.datasource.password}") String dbPassword) {
        this.production = production;
        this.jwtToken = jwtToken;
        this.dbPassword = dbPassword;
    }

    @Override
    public void afterPropertiesSet() {
        if (!production) return;

        List<String> insecure = new ArrayList<>();
        if (DEFAULT_JWT_TOKEN.equals(jwtToken)) insecure.add("JWT_TOKEN");
        if (DEFAULT_DB_PASSWORD.equals(dbPassword)) insecure.add("DB_PASSWORD");
        if (!insecure.isEmpty()) {
            throw new IllegalStateException(
                    "IS_PROD=true requires explicit values for: " + String.join(", ", insecure)
                            + " (development defaults are in use)");
        }
    }
}
