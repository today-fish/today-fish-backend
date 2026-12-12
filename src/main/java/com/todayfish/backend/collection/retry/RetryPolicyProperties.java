package com.todayfish.backend.collection.retry;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.Map;
import java.util.Objects;

@ConfigurationProperties(prefix = "collection.retry")
public record RetryPolicyProperties(
        Map<String, RetryPolicy> policies
) {

    public RetryPolicyProperties {
        Objects.requireNonNull(policies, "policies");

        if (policies.isEmpty()) {
            throw new IllegalArgumentException("polices must not be empty");
        }

        policies.forEach((key, value) -> {
            validatePolicyKey(key);
            Objects.requireNonNull(value, "value of " + key);
        });

        policies = Map.copyOf(policies);
    }

    public RetryPolicy getPolicy(String retryPolicyKey) {
        validatePolicyKey(retryPolicyKey);

        RetryPolicy retryPolicy = policies.get(retryPolicyKey);

        if (retryPolicy == null) {
            throw new IllegalArgumentException("Not Found RetryPolicy, retryPolicyKey: " + retryPolicyKey);
        }

        return retryPolicy;
    }

    private static void validatePolicyKey(String key) {
        if (key == null || key.isBlank() || key.length() > 255) {
            throw new IllegalArgumentException("Invalid Policy key: " + key);
        }
    }
}