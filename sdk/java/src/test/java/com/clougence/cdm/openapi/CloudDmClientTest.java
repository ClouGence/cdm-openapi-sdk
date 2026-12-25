package com.clougence.cdm.openapi;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.URI;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.clougence.cdm.openapi.model.CreateRoleRequest;
import com.clougence.cdm.openapi.model.CreateSubAccountRequest;
import com.clougence.cdm.openapi.model.ExecuteOperationRequest;
import com.clougence.cdm.openapi.model.ListDataSourceTypesResponse;
import com.clougence.cdm.openapi.model.ListDataSourcesRequest;
import com.clougence.cdm.openapi.model.RoleByIdRequest;
import com.clougence.cdm.openapi.model.RoleResPath;
import com.clougence.cdm.openapi.model.UpdateRoleRequest;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

class CloudDmClientTest {
    private static final String       CONTEXT         = "/console";
    private static final String       ACCESS_KEY      = "fixture-access-key";
    private static final String       SECRET_KEY      = "fixture-secret-\u6d4b\u8bd5";

    private final List<SentRequest>   sent            = new CopyOnWriteArrayList<>();
    private final Map<String, byte[]> writes          = new HashMap<>();
    private final AtomicInteger       accountsCreated = new AtomicInteger();
    private HttpServer                server;
    private CloudDmClient             client;
    private volatile boolean          returnProxyError;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(CONTEXT, this::handle);
        server.start();
        client = new CloudDmClient("http://127.0.0.1:" + server.getAddress().getPort() + CONTEXT + "/", ACCESS_KEY, SECRET_KEY);
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    @Test
    void signsEmptyAndPagedRequestsAndPreservesTheRawQuery() throws Exception {
        assertEquals("MySQL", client.listDataSourceTypes().getData().get(0).getDataSourceType());
        assertEquals("{}", new String(sent.get(0).body(), UTF_8));
        assertNull(sent.get(0).headers().getFirst("Idempotency-Key"));

        var page = client.dataSources().listDataSources(new ListDataSourcesRequest().pageNumber(1).pageSize(20));
        assertEquals(Long.MAX_VALUE, page.getData().getItems().get(0).getDataSourceId());
        assertNull(page.getData().getItems().get(0).getEnvId());

        var api = client.dataSources().getApiClient();
        var call = api.buildCall(null, "/api/open/v1/datasource/listDataSourceTypes", "POST", List.of(new Pair("hint", "a+b /"), new Pair("hint", "second")), List.of(), Map
            .of(), new HashMap<>(Map.of("Content-Type", "application/json")), new HashMap<>(), Map.of(), new String[0], null);
        api.execute(call, ListDataSourceTypesResponse.class);
        assertEquals("hint=a%2Bb%20%2F&hint=second", sent.get(2).uri().getRawQuery());

        assertEquals(3, sent.size());
        for (SentRequest request : sent) {
            verifySignature(request);
        }
    }

    @Test
    void replaysTheSameWriteWithAFreshSignatureAndParsesConflicts() throws Exception {
        var request = new CreateSubAccountRequest().account("fixture-user").userName("\u6d4b\u8bd5\u7528\u6237").roleId(7L).initialPassword("fixture-password");
        var write = client.prepareCreateSubAccount("fixture-key", request);
        var first = write.execute();
        request.userName("Changed after preparing the write");
        var replay = write.execute();

        assertEquals("fixture-key", write.getIdempotencyKey());
        assertEquals(201, first.getStatusCode());
        assertEquals(201, replay.getStatusCode());
        assertEquals(first.getData().getRequestId(), replay.getData().getRequestId());
        assertEquals(first.getData().getData().getUid(), replay.getData().getData().getUid());
        assertEquals(1, accountsCreated.get());
        assertArrayEquals(sent.get(0).body(), sent.get(1).body());
        assertEquals("fixture-key", sent.get(0).headers().getFirst("Idempotency-Key"));
        assertEquals("fixture-key", sent.get(1).headers().getFirst("Idempotency-Key"));
        assertNotEquals(sent.get(0).headers().getFirst("SignatureNonce"), sent.get(1).headers().getFirst("SignatureNonce"));
        assertNotEquals(sent.get(0).headers().getFirst("Signature"), sent.get(1).headers().getFirst("Signature"));

        var conflict = assertThrows(CloudDmApiException.class, () -> client.accounts().createSubAccount("fixture-key", request));
        assertEquals(409, conflict.getStatusCode());
        assertEquals("STATE_CONFLICT", conflict.getErrorCode());
        assertEquals("request-conflict", conflict.getRequestId());
        assertEquals("Idempotency key conflicts with the request.", conflict.getServerMessage());
        assertEquals(1, accountsCreated.get());

        assertThrows(ApiException.class, () -> client.accounts().createSubAccount(" invalid ", request));
        assertEquals(3, sent.size());
        for (SentRequest attempt : sent) {
            verifySignature(attempt);
        }
    }

    @Test
    void executesSqlAndPreservesNumericValuesAndResultTypes() throws Exception {
        var response = client.data().executeOperation(sqlRequest());
        var results = response.getData().getResults();
        var row = results.get(0).getSqlResultSet().getRows().get(0);
        assertEquals(new BigDecimal("92233720368547758081234"), row.get(0));
        assertEquals(new BigDecimal("0.1234567890123456789"), row.get(1));
        assertNull(row.get(2));
        assertEquals(Long.MAX_VALUE, results.get(1).getSqlUpdateCount().getAffectedRows());
        assertEquals(1, sent.size());
        assertNull(sent.get(0).headers().getFirst("Idempotency-Key"));
        verifySignature(sent.get(0));
    }

    @Test
    void managesRolesAndReplaysPreparedRoleCreation() throws Exception {
        var labels = client.listRoleAuthLabels();
        assertEquals("RDP_DS_MANAGE", labels.getData().get(0).getKey());
        assertEquals("{}", new String(sent.get(0).body(), UTF_8));

        var createRequest = new CreateRoleRequest().roleName("analyst")
            .authLabelList(List.of("DM_QUERY_CONSOLE"))
            .roleResPaths(List.of(new RoleResPath().envId(3L), new RoleResPath().dsId(42L).path(List.of("sales", "orders"))));
        var write = client.prepareCreateRole("role-key", createRequest);
        var first = write.execute();
        createRequest.roleName("changed-after-prepare");
        var replay = write.execute();
        assertEquals(201, first.getStatusCode());
        assertEquals(201, replay.getStatusCode());
        assertEquals(10L, first.getData().getData().getRoleId());
        assertArrayEquals(sent.get(1).body(), sent.get(2).body());

        var detail = client.roles().getRole(new RoleByIdRequest().roleId(10L));
        assertEquals("analyst", detail.getData().getRoleName());
        assertEquals(2, detail.getData().getRoleResPaths().size());
        assertEquals(3L, detail.getData().getRoleResPaths().get(0).getEnvId());
        assertEquals(42L, detail.getData().getRoleResPaths().get(1).getDsId());
        assertEquals(List.of("sales", "orders"), detail.getData().getRoleResPaths().get(1).getPath());

        client.roles().updateRole("role-rename-key", new UpdateRoleRequest().roleId(10L).roleName("analyst-v2"));
        assertEquals("{\"roleId\":10,\"roleName\":\"analyst-v2\"}", new String(sent.get(4).body(), UTF_8));
        client.roles().updateRole("role-clear-key", new UpdateRoleRequest().roleId(10L).roleResPaths(List.of()));
        assertEquals("{\"roleId\":10,\"roleResPaths\":[]}", new String(sent.get(5).body(), UTF_8));

        assertEquals(6, sent.size());
        for (SentRequest request : sent) {
            verifySignature(request);
        }
    }

    @Test
    void retainsProxyErrorsAndDoesNotAutomaticallyResendSql() throws Exception {
        returnProxyError = true;
        var failure = assertThrows(CloudDmApiException.class, () -> client.data().executeOperation(sqlRequest()));
        assertEquals(503, failure.getStatusCode());
        assertNull(failure.getRequestId());
        assertNull(failure.getErrorCode());
        assertEquals("<html>proxy response</html>", failure.getResponseBody());
        assertFalse(failure.getMessage().contains("proxy response"));
        assertEquals(1, sent.size());
        verifySignature(sent.get(0));
    }

    private static ExecuteOperationRequest sqlRequest() {
        return new ExecuteOperationRequest().dataSourceId(42L).namespacePath(List.of("sample")).sql("SELECT 1");
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            Headers headers = new Headers();
            headers.putAll(exchange.getRequestHeaders());
            var request = new SentRequest(exchange.getRequestMethod(), exchange.getRequestURI(), headers, exchange.getRequestBody().readAllBytes());
            sent.add(request);
            switch (request.uri().getRawPath()) {
                case CONTEXT + "/api/open/v1/datasource/listDataSourceTypes" -> reply(exchange, 200, """
                        {"requestId":"types","code":"OK","msg":"ok","data":[{"dataSourceType":"MySQL",
                          "operations":["listDataSources"],"namespaceLevels":["SCHEMA"]}]}
                        """);
                case CONTEXT + "/api/open/v1/datasource/listDataSources" -> reply(exchange, 200, """
                        {"requestId":"sources","code":"OK","msg":"ok","data":{"total":1,"items":[{
                          "dataSourceId":9223372036854775807,"instanceId":"instance","instanceDesc":"Sample",
                          "dataSourceType":"MySQL","envId":null,"lifeCycleState":"CREATED"}]}}
                        """);
                case CONTEXT + "/api/open/v1/account/createSubAccount" -> createAccount(exchange, request);
                case CONTEXT + "/api/open/v1/role/listRoleAuthLabels" -> reply(exchange, 200, """
                        {"requestId":"labels","code":"OK","msg":"ok","data":[{
                          "key":"RDP_DS_MANAGE","category":"CAT_RDP_DS","include":["RDP_DS_READ"],"mustSelectAndReadOnly":false}]}
                        """);
                case CONTEXT + "/api/open/v1/role/createRole" -> reply(exchange, 201, """
                        {"requestId":"role-created","code":"OK","msg":"ok","data":{
                          "roleId":10,"roleName":"analyst","innerTag":false}}
                        """);
                case CONTEXT + "/api/open/v1/role/getRole" -> reply(exchange, 200, """
                        {"requestId":"role-detail","code":"OK","msg":"ok","data":{
                          "roleId":10,"roleName":"analyst","innerTag":false,"authLabelList":["DM_QUERY_CONSOLE"],
                          "roleResPaths":[{"envId":3},{"dsId":42,"path":["sales","orders"]}]}}
                        """);
                case CONTEXT + "/api/open/v1/role/updateRole" -> reply(exchange, 200, """
                        {"requestId":"role-updated","code":"OK","msg":"ok","data":{"roleId":10}}
                        """);
                case CONTEXT + "/api/open/v1/data/executeOperation" -> executeSql(exchange);
                default -> reply(exchange, 404, "{}");
            }
        }
    }

    private void createAccount(HttpExchange exchange, SentRequest request) throws IOException {
        String key = request.headers().getFirst("Idempotency-Key");
        byte[] previous = writes.putIfAbsent(key, request.body());
        if (previous != null && !Arrays.equals(previous, request.body())) {
            reply(exchange, 409, """
                    {"requestId":"request-conflict","code":"STATE_CONFLICT",
                     "msg":"Idempotency key conflicts with the request.","data":null}
                    """);
            return;
        }
        if (previous == null) {
            accountsCreated.incrementAndGet();
        }
        reply(exchange, 201, """
                {"requestId":"created","code":"OK","msg":"ok","data":{
                 "uid":"fixture-uid","account":"fixture-user","roleId":7,"enabled":true}}
                """);
    }

    private void executeSql(HttpExchange exchange) throws IOException {
        if (returnProxyError) {
            exchange.getResponseHeaders().set("Content-Type", "text/html");
            exchange.getResponseHeaders().set("Retry-After", "0");
            reply(exchange, 503, "<html>proxy response</html>");
            return;
        }
        reply(exchange, 200, """
                {"requestId":"query","code":"OK","msg":"ok","data":{"results":[
                  {"type":"RESULT_SET","columns":[{"name":"big","type":"BIGINT"},
                    {"name":"fraction","type":"DECIMAL"},{"name":"missing","type":"VARCHAR"}],
                    "rows":[[92233720368547758081234,0.1234567890123456789,null]],"truncated":false},
                  {"type":"UPDATE_COUNT","affectedRows":9223372036854775807}]}}
                """);
    }

    private static void reply(HttpExchange exchange, int status, String content) throws IOException {
        byte[] body = content.getBytes(UTF_8);
        exchange.getResponseHeaders().putIfAbsent("Content-Type", List.of("application/json"));
        exchange.sendResponseHeaders(status, body.length);
        exchange.getResponseBody().write(body);
    }

    private static void verifySignature(SentRequest request) throws Exception {
        assertEquals("POST", request.method());
        assertTrue(request.uri().getRawPath().startsWith(CONTEXT + "/api/open/v1/"));
        var headers = request.headers();
        assertEquals(ACCESS_KEY, headers.getFirst("AccessKeyId"));
        assertEquals("HmacSHA256", headers.getFirst("SignatureMethod"));
        String timestamp = headers.getFirst("Timestamp");
        assertTrue(Duration.between(Instant.parse(timestamp), Instant.now()).abs().compareTo(Duration.ofMinutes(5)) < 0);
        String nonce = headers.getFirst("SignatureNonce");
        assertTrue(nonce != null && !nonce.isEmpty());

        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(request.body()));
        String canonical = String.join("\n", "POST", request.uri().getRawPath().substring(CONTEXT.length()), Objects
            .toString(request.uri().getRawQuery(), ""), ACCESS_KEY, "HmacSHA256", timestamp, nonce, Objects.toString(headers.getFirst("Idempotency-Key"), ""), hash);
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(SECRET_KEY.getBytes(UTF_8), "HmacSHA256"));
        assertEquals(Base64.getEncoder().encodeToString(mac.doFinal(canonical.getBytes(UTF_8))), headers.getFirst("Signature"));
    }

    private record SentRequest(String method, URI uri, Headers headers, byte[] body) {
    }
}
