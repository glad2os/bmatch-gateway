package io.bmatch.gateway.configuration;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ProductionSecretsValidatorTest {

    @Test
    void developmentDefaultsAreAllowedOutsideProduction() {
        assertDoesNotThrow(() -> validate(false,
                ProductionSecretsValidator.DEFAULT_JWT_TOKEN,
                ProductionSecretsValidator.DEFAULT_DB_PASSWORD));
    }

    @Test
    void productionRejectsDevelopmentDefaults() {
        IllegalStateException error = assertThrows(IllegalStateException.class, () -> validate(true,
                ProductionSecretsValidator.DEFAULT_JWT_TOKEN,
                ProductionSecretsValidator.DEFAULT_DB_PASSWORD));

        assertEquals(
                "IS_PROD=true requires explicit values for: JWT_TOKEN, DB_PASSWORD (development defaults are in use)",
                error.getMessage());
    }

    @Test
    void productionNamesOnlyTheMissingSecret() {
        IllegalStateException error = assertThrows(IllegalStateException.class, () -> validate(true,
                "a-real-secret", ProductionSecretsValidator.DEFAULT_DB_PASSWORD));

        assertEquals(
                "IS_PROD=true requires explicit values for: DB_PASSWORD (development defaults are in use)",
                error.getMessage());
    }

    @Test
    void productionPassesWithExplicitSecrets() {
        assertDoesNotThrow(() -> validate(true, "a-real-secret", "a-real-password"));
    }

    private void validate(boolean production, String jwtToken, String dbPassword) {
        new ProductionSecretsValidator(production, jwtToken, dbPassword).afterPropertiesSet();
    }
}
