package com.clougence.cdm.openapi;

import okhttp3.Call;

/** A management write that can be replayed with the original request body and idempotency key. */
public final class PreparedWrite<T> {
    private final ApiClient apiClient;
    private final Call call;
    private final Class<T> responseType;

    PreparedWrite(ApiClient apiClient, Call call, Class<T> responseType) {
        this.apiClient = apiClient;
        this.call = call;
        this.responseType = responseType;
    }

    /** @return the key shared by all attempts of this write */
    public String getIdempotencyKey() {
        return call.request().header(CloudDmSigningInterceptor.IDEMPOTENCY_KEY);
    }

    /**
     * Sends the captured request with a fresh signature, timestamp, and nonce.
     *
     * @return the HTTP response and its CloudDM envelope
     * @throws ApiException if the attempt fails
     */
    public ApiResponse<T> execute() throws ApiException {
        return apiClient.execute(call.clone(), responseType);
    }
}
