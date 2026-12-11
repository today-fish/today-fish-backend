package com.todayfish.backend.collection.request;

import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

public final class RequestKeyGenerator {
    private static final String VERSION = "v1";
    private static final String DELIMITER = "|";
    private static final JsonMapper JSON_MAPPER = JsonMapper.builder().build();

    private RequestKeyGenerator() {
    }

    public static String generateRequestKey(UUID jobId, Map<String, Object> requestParams) {
        Objects.requireNonNull(jobId, "jobId");
        Map<String, Object> normalizedParams = RequestParameters.immutableCopy(requestParams);

        String canonicalJson = JSON_MAPPER.writeValueAsString(new TreeMap<>(normalizedParams));
        String digest = sha256(canonicalJson);

        return String.join(DELIMITER, "request", VERSION, jobId.toString(), digest);
    }

    private static String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);

        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm is unavailable");
        }
    }
}
