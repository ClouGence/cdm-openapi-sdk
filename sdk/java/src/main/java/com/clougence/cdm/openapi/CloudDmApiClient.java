package com.clougence.cdm.openapi;

import com.clougence.cdm.openapi.model.ExecuteOperationResponse;
import com.google.gson.Gson;
import com.google.gson.JsonParseException;
import com.google.gson.ToNumberPolicy;
import java.io.IOException;
import java.io.Reader;
import java.lang.reflect.Type;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import okhttp3.HttpUrl;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;

final class CloudDmApiClient extends ApiClient {
    private static final Gson SQL_JSON = JSON.getGson().newBuilder()
            .setObjectToNumberStrategy(ToNumberPolicy.BIG_DECIMAL)
            .create();

    CloudDmApiClient(String baseUrl, String accessKeyId, String secretKey) {
        setBasePath(normalizeBaseUrl(baseUrl));
        setHttpClient(getHttpClient().newBuilder()
                .readTimeout(30, TimeUnit.SECONDS)
                .retryOnConnectionFailure(false)
                .followRedirects(false)
                .addInterceptor(new CloudDmSigningInterceptor(accessKeyId, secretKey))
                .build());
    }

    @Override
    public Request buildRequest(String baseUrl, String path, String method, List<Pair> queryParams,
            List<Pair> collectionQueryParams, Object body, Map<String, String> headerParams,
            Map<String, String> cookieParams, Map<String, Object> formParams, String[] authNames,
            ApiCallback callback) throws ApiException {
        String idempotencyKey = headerParams.get(CloudDmSigningInterceptor.IDEMPOTENCY_KEY);
        if (idempotencyKey != null && !CloudDmSigningInterceptor.VISIBLE_ASCII.matcher(idempotencyKey).matches()) {
            throw new ApiException("Idempotency-Key must contain 1 to 128 visible ASCII characters.");
        }
        return super.buildRequest(baseUrl, path, method, queryParams, collectionQueryParams, body, headerParams,
                        cookieParams, formParams, authNames, callback)
                .newBuilder()
                .tag(String.class, path)
                .build();
    }

    @Override
    public <T> T handleResponse(Response response, Type returnType) throws ApiException {
        if (response.isSuccessful()) {
            return super.handleResponse(response, returnType);
        }

        Map<String, List<String>> headers = response.headers().toMultimap();
        try (ResponseBody body = response.body()) {
            throw new CloudDmApiException(response.code(), headers, body == null ? null : body.string(), null);
        } catch (IOException e) {
            throw new CloudDmApiException(response.code(), headers, null, e);
        }
    }

    @Override
    public <T> T deserialize(Response response, Type returnType) throws ApiException {
        if (returnType != ExecuteOperationResponse.class || response.body() == null
                || !isJsonMime(response.header("Content-Type", "application/json"))) {
            return super.deserialize(response, returnType);
        }

        try (Reader body = response.body().charStream()) {
            return SQL_JSON.fromJson(body, returnType);
        } catch (IOException | JsonParseException e) {
            throw new ApiException("Could not decode the CloudDM SQL response.", e,
                    response.code(), response.headers().toMultimap());
        }
    }

    private static String normalizeBaseUrl(String baseUrl) {
        HttpUrl url = baseUrl == null ? null : HttpUrl.parse(baseUrl);
        if (url == null || !url.username().isEmpty() || !url.password().isEmpty()
                || url.encodedQuery() != null || url.encodedFragment() != null) {
            throw new IllegalArgumentException("The CloudDM base URL must be an HTTP(S) installation URL.");
        }
        return url.toString().replaceFirst("/+$", "");
    }
}
