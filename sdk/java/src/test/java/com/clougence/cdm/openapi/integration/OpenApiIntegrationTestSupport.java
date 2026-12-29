package com.clougence.cdm.openapi.integration;

import static org.junit.jupiter.api.Assertions.*;

import java.util.UUID;

import org.junit.jupiter.api.function.Executable;

import com.clougence.cdm.openapi.CloudDmApiException;
import com.clougence.cdm.openapi.CloudDmClient;

/**
 * Shared configuration and helpers for live CloudDM OpenAPI V1 integration tests.
 *
 * <p>All tests in this package are {@link org.junit.jupiter.api.Disabled} by default so normal
 * {@code ./gradlew test} runs remain offline and self-contained.
 *
 * <p>To run against a live CloudDM instance from the command line without editing any test file:
 * <pre>{@code
 * CLOUDDM_BASE_URL=http://localhost:8222 \
 * CLOUDDM_ACCESS_KEY_ID=<your-ak> \
 * CLOUDDM_SECRET_KEY=<your-sk> \
 * ./gradlew test --tests 'com.clougence.cdm.openapi.integration.*' \
 *   -Djunit.jupiter.conditions.deactivate=org.junit.*DisabledCondition
 * }</pre>
 *
 * <p>Or remove {@code @Disabled} on individual tests in your IDE and set the environment variables
 * (or {@code -Dclouddm.baseUrl}, {@code -Dclouddm.accessKeyId}, {@code -Dclouddm.secretKey}).
 */
abstract class OpenApiIntegrationTestSupport {
    static final String DISABLED_REASON =
            "Live integration test; remove @Disabled or pass -Djunit.jupiter.conditions.deactivate=org.junit.*DisabledCondition";

    private static final String DEFAULT_BASE_URL = "http://localhost:8222";

    protected CloudDmClient createClient() {
        String baseUrl = readConfig("clouddm.baseUrl", "CLOUDDM_BASE_URL", DEFAULT_BASE_URL);
        String accessKeyId = requireConfig("clouddm.accessKeyId", "CLOUDDM_ACCESS_KEY_ID");
        String secretKey = requireConfig("clouddm.secretKey", "CLOUDDM_SECRET_KEY");
        return new CloudDmClient(baseUrl, accessKeyId, secretKey);
    }

    protected static String readConfig(String propertyKey, String envKey, String defaultValue) {
        String value = System.getProperty(propertyKey);
        if (value == null || value.isBlank()) {
            value = System.getenv(envKey);
        }
        return (value == null || value.isBlank()) ? defaultValue : value.trim();
    }

    protected static String requireConfig(String propertyKey, String envKey) {
        String value = readConfig(propertyKey, envKey, null);
        assertNotNull(value, () -> "Missing required configuration: set -D" + propertyKey + " or env " + envKey);
        return value;
    }

    protected static String uniqueKey(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().replace("-", "");
    }

    protected static String uniqueName(String prefix) {
        return prefix + "_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
    }

    protected static CloudDmApiException assertApiError(int expectedStatus, String expectedErrorCode, Executable action) {
        CloudDmApiException ex = assertThrows(CloudDmApiException.class, action);
        assertEquals(expectedStatus, ex.getStatusCode(), () -> "Unexpected HTTP status: " + ex.getResponseBody());
        assertEquals(expectedErrorCode, ex.getErrorCode(), () -> "Unexpected error code: " + ex.getResponseBody());
        assertNotNull(ex.getRequestId());
        return ex;
    }
}
