package com.clougence.cdm.openapi;

import java.io.IOException;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;
import okhttp3.Interceptor;
import okhttp3.MediaType;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okio.Buffer;
import okio.BufferedSink;
import okio.ByteString;

final class CloudDmSigningInterceptor implements Interceptor {
    static final String IDEMPOTENCY_KEY = "Idempotency-Key";
    static final Pattern VISIBLE_ASCII = Pattern.compile("[!-~]{1,128}");
    private static final String SIGNATURE_METHOD = "HmacSHA256";

    private final String accessKeyId;
    private final ByteString secretKey;

    CloudDmSigningInterceptor(String accessKeyId, String secretKey) {
        if (accessKeyId == null || !VISIBLE_ASCII.matcher(accessKeyId).matches()) {
            throw new IllegalArgumentException("The access key ID must contain 1 to 128 visible ASCII characters.");
        }
        if (secretKey == null || secretKey.trim().isEmpty()) {
            throw new IllegalArgumentException("The secret key is required.");
        }
        this.accessKeyId = accessKeyId;
        this.secretKey = ByteString.encodeUtf8(secretKey);
    }

    @Override
    public Response intercept(Chain chain) throws IOException {
        Request request = chain.request();
        String applicationPath = request.tag(String.class);
        RequestBody body = request.body();
        if (applicationPath == null || body == null) {
            throw new IOException("CloudDM requests require an application path and a body.");
        }

        Buffer buffer = new Buffer();
        body.writeTo(buffer);
        ByteString payload = buffer.readByteString();
        String timestamp = Instant.now().toString();
        String nonce = UUID.randomUUID().toString();
        String signingInput = String.join("\n", request.method(), applicationPath,
                Objects.toString(request.url().encodedQuery(), ""), accessKeyId, SIGNATURE_METHOD, timestamp, nonce,
                Objects.toString(request.header(IDEMPOTENCY_KEY), ""), payload.sha256().hex());
        String signature = ByteString.encodeUtf8(signingInput).hmacSha256(secretKey).base64();

        Request signed = request.newBuilder()
                .header("AccessKeyId", accessKeyId)
                .header("SignatureMethod", SIGNATURE_METHOD)
                .header("Timestamp", timestamp)
                .header("SignatureNonce", nonce)
                .header("Signature", signature)
                .method(request.method(), new RequestBody() {
                    @Override
                    public MediaType contentType() {
                        return body.contentType();
                    }

                    @Override
                    public long contentLength() {
                        return payload.size();
                    }

                    @Override
                    public boolean isOneShot() {
                        // The signature nonce can only be used for a single send.
                        return true;
                    }

                    @Override
                    public void writeTo(BufferedSink sink) throws IOException {
                        sink.write(payload);
                    }
                })
                .build();
        return chain.proceed(signed);
    }
}
