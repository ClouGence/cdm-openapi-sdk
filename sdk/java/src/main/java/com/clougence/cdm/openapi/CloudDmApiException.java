package com.clougence.cdm.openapi;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;
import java.util.List;
import java.util.Map;

/** An unsuccessful HTTP response from a CloudDM request. */
public final class CloudDmApiException extends ApiException {
    private static final long serialVersionUID = 1L;

    private final String requestId;
    private final String errorCode;
    private final String serverMessage;

    CloudDmApiException(int statusCode, Map<String, List<String>> headers, String body, Throwable cause) {
        super("CloudDM HTTP " + statusCode, cause, statusCode, headers, body);
        JsonObject envelope = errorEnvelope(body);
        requestId = textField(envelope, "requestId");
        errorCode = textField(envelope, "code");
        serverMessage = textField(envelope, "msg");
    }

    /** @return the HTTP response status */
    public int getStatusCode() {
        return getCode();
    }

    /** @return the CloudDM request identifier, or null when unavailable */
    public String getRequestId() {
        return requestId;
    }

    /** @return the CloudDM error code, or null when unavailable */
    public String getErrorCode() {
        return errorCode;
    }

    /** @return the CloudDM error message, or null when unavailable */
    public String getServerMessage() {
        return serverMessage;
    }

    @Override
    public String getMessage() {
        return "CloudDM HTTP " + getStatusCode()
                + (errorCode == null ? "" : " " + errorCode)
                + (requestId == null ? "" : " (requestId " + requestId + ")");
    }

    private static JsonObject errorEnvelope(String body) {
        if (body != null) {
            try {
                JsonElement value = JsonParser.parseString(body);
                if (value.isJsonObject()) {
                    return value.getAsJsonObject();
                }
            } catch (JsonParseException ignored) {
                // Some intermediaries return non-JSON error bodies.
            }
        }
        return new JsonObject();
    }

    private static String textField(JsonObject envelope, String name) {
        JsonElement field = envelope.get(name);
        return field != null && field.isJsonPrimitive() && field.getAsJsonPrimitive().isString()
                ? field.getAsString() : null;
    }
}
