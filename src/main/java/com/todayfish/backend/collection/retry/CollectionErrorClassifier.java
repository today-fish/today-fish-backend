package com.todayfish.backend.collection.retry;

import com.todayfish.backend.collection.publicapi.exception.CollectionResponseException;
import org.springframework.http.HttpStatusCode;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import tools.jackson.core.exc.InputCoercionException;
import tools.jackson.core.exc.StreamReadException;

import javax.net.ssl.SSLException;
import java.net.*;
import java.net.http.HttpTimeoutException;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Objects;
import java.util.Set;

@Component
public class CollectionErrorClassifier {

    private CollectionErrorCode classifyHttpError(int statusCode) {
        HttpStatusCode httpCode = HttpStatusCode.valueOf(statusCode);
        return switch (httpCode.value()) {
            case 408 -> CollectionErrorCode.HTTP_REQUEST_TIMEOUT;
            case 429 -> CollectionErrorCode.HTTP_RATE_LIMITED;
            case 401, 403 -> CollectionErrorCode.HTTP_AUTH_ERROR;
            default -> {
                if (httpCode.is4xxClientError()) {
                    yield CollectionErrorCode.HTTP_CLIENT_ERROR;
                }

                if (httpCode.is5xxServerError()) {
                    yield CollectionErrorCode.HTTP_SERVER_ERROR;
                }

                yield CollectionErrorCode.HTTP_UNEXPECTED_STATUS;
            }
        };
    }

    public CollectionErrorCode classify(RuntimeException exception) {
        Objects.requireNonNull(exception, "exception");

        return switch (exception) {
            case CollectionResponseException responseException -> classifyResponseError(responseException);
            case ResourceAccessException resourceAccessException -> classifyNetworkError(resourceAccessException);
            case IllegalArgumentException _ -> CollectionErrorCode.INVALID_REQUEST;
            default -> CollectionErrorCode.UNEXPECTED_ERROR;
        };
    }

    private CollectionErrorCode classifyResponseError(CollectionResponseException exception) {
        CollectionResponseException.FailureType failureType = exception.failureType();
        return switch (failureType) {
            case HTTP_ERROR -> classifyHttpError(exception.rawApiResponse().statusCode());
            case PROVIDER_ERROR -> CollectionErrorCode.PROVIDER_ERROR;
            case INVALID_RESPONSE -> classifyInvalidResponse(exception);
        };
    }

    private CollectionErrorCode classifyNetworkError(ResourceAccessException exception) {
        Throwable cause = exception.getCause();
        Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());

        CollectionErrorCode result = CollectionErrorCode.TRANSPORT_ERROR;

        while (cause != null && visited.add(cause)) {
            if (cause instanceof BindException ||
                    cause instanceof SSLException ||
                    cause instanceof UnknownHostException) {
                return CollectionErrorCode.TRANSPORT_ERROR;
            }

            if (cause instanceof SocketTimeoutException || cause instanceof HttpTimeoutException) {
                result = CollectionErrorCode.NETWORK_TIMEOUT;
            } else if (cause instanceof SocketException && result != CollectionErrorCode.NETWORK_TIMEOUT) {
                result = CollectionErrorCode.NETWORK_ERROR;
            }
            cause = cause.getCause();
        }
        return result;
    }

    private CollectionErrorCode classifyInvalidResponse(CollectionResponseException exception) {
        Throwable cause = exception.getCause();

        Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());

        while (cause != null && visited.add(cause)) {
            if (cause instanceof InputCoercionException) {
                return CollectionErrorCode.INVALID_RESPONSE;
            }

            if (cause instanceof StreamReadException) {
                return CollectionErrorCode.JSON_PARSE_ERROR;
            }
            cause = cause.getCause();
        }
        return CollectionErrorCode.INVALID_RESPONSE;

    }
}
