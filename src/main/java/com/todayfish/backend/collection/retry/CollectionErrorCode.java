package com.todayfish.backend.collection.retry;

public enum CollectionErrorCode {

    NETWORK_TIMEOUT(true),
    NETWORK_ERROR(true),
    HTTP_REQUEST_TIMEOUT(true),
    HTTP_RATE_LIMITED(true),
    HTTP_SERVER_ERROR(true),
    JSON_PARSE_ERROR(true),
    HTTP_AUTH_ERROR(false),
    HTTP_CLIENT_ERROR(false),
    HTTP_UNEXPECTED_STATUS(false),
    PROVIDER_ERROR(false),
    INVALID_RESPONSE(false),
    INVALID_REQUEST(false),
    TRANSPORT_ERROR(false),
    UNEXPECTED_ERROR(false);

    private final boolean retryable;

    CollectionErrorCode(boolean retryable) {
        this.retryable = retryable;
    }

    public boolean isRetryable() {
        return this.retryable;
    }
}
