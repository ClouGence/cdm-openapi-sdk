package com.clougence.cdm.openapi.integration;

import static org.junit.jupiter.api.Assertions.*;

import java.util.*;

import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;

import com.clougence.cdm.openapi.CloudDmApiException;
import com.clougence.cdm.openapi.CloudDmClient;
import com.clougence.cdm.openapi.model.*;

/**
 * Live integration tests covering all 3 Metadata endpoints and the Data SQL execution endpoint:
 * listNamespaces, listTables, getTable, executeOperation.
 *
 * <p>By default, this test discovers a reachable data source, namespace, and table automatically.
 * You can also pin them via {@code CLOUDDM_TEST_DATASOURCE_ID}, {@code CLOUDDM_TEST_NAMESPACE_PATH}
 * (comma-separated segments), and {@code CLOUDDM_TEST_SQL}.
 */
class MetadataAndDataOpenApiIT extends OpenApiIntegrationTestSupport {

    @Test
    @Disabled(DISABLED_REASON)
    void listNamespacesTablesGetTableAndExecuteOperation() throws Exception {
        CloudDmClient client = createClient();

        Map<String, List<String>> namespaceLevelsByType = new HashMap<>();
        for (DataSourceType type : client.listDataSourceTypes().getData()) {
            namespaceLevelsByType.put(type.getDataSourceType(), type.getNamespaceLevels());
        }

        DataSourceSummary targetDs = resolveTargetDataSource(client);
        assertNotNull(targetDs, "No accessible data source found; register a reachable data source or set CLOUDDM_TEST_DATASOURCE_ID");

        int expectedDepth = Math.max(1, namespaceLevelsByType
                .getOrDefault(targetDs.getDataSourceType(), Collections.singletonList("SCHEMA"))
                .size());

        List<List<String>> leafNamespaces = resolveLeafNamespaces(client, targetDs.getDataSourceId(), expectedDepth);
        assertFalse(leafNamespaces.isEmpty(), "Expected at least one visible namespace for data source " + targetDs.getDataSourceId());

        // 2. listTables: scan leaf namespaces until finding one with tables/views (or fall back to the first)
        List<String> chosenNamespace = leafNamespaces.get(0);
        TableSummary chosenTable = null;
        for (List<String> candidate : leafNamespaces) {
            var tablePage = client.metadata().listTables(new ListTablesRequest()
                    .dataSourceId(targetDs.getDataSourceId())
                    .namespacePath(candidate)
                    .pageNumber(1)
                    .pageSize(20));
            assertEquals(ListTablesResponse.CodeEnum.OK, tablePage.getCode());
            assertNotNull(tablePage.getData().getItems());
            if (!tablePage.getData().getItems().isEmpty()) {
                chosenNamespace = candidate;
                chosenTable = tablePage.getData().getItems().get(0);
                break;
            }
        }

        // Also test objectType filter on listTables
        var filteredTables = client.metadata().listTables(new ListTablesRequest()
                .dataSourceId(targetDs.getDataSourceId())
                .namespacePath(chosenNamespace)
                .objectType(chosenTable != null ? chosenTable.getObjectType() : TableObjectType.TABLE)
                .pageNumber(1)
                .pageSize(20));
        assertEquals(ListTablesResponse.CodeEnum.OK, filteredTables.getCode());

        // 3. getTable (when at least one table/view exists in the discovered namespaces)
        if (chosenTable != null) {
            var tableDetail = client.metadata().getTable(new GetTableRequest()
                    .dataSourceId(targetDs.getDataSourceId())
                    .namespacePath(chosenNamespace)
                    .objectType(chosenTable.getObjectType())
                    .tableName(chosenTable.getTableName()));
            assertEquals(GetTableResponse.CodeEnum.OK, tableDetail.getCode());
            assertEquals(chosenTable.getTableName(), tableDetail.getData().getTableName());
            assertEquals(chosenTable.getObjectType(), tableDetail.getData().getObjectType());
            assertNotNull(tableDetail.getData().getColumns());
            assertNotNull(tableDetail.getData().getPrimaryKey());
            assertNotNull(tableDetail.getData().getIndexes());
        }

        // 4. executeOperation (safe read-only query)
        String defaultSql = "Oracle".equalsIgnoreCase(targetDs.getDataSourceType()) ? "SELECT 1 FROM DUAL" : "SELECT 1";
        String sql = readConfig("clouddm.test.sql", "CLOUDDM_TEST_SQL", defaultSql);
        var execResp = client.data().executeOperation(new ExecuteOperationRequest()
                .dataSourceId(targetDs.getDataSourceId())
                .namespacePath(chosenNamespace)
                .sql(sql)
                .maxRows(10));
        assertEquals(ExecuteOperationResponse.CodeEnum.OK, execResp.getCode());
        assertNotNull(execResp.getData());
        assertNotNull(execResp.getData().getResults());
        assertFalse(execResp.getData().getResults().isEmpty(), "Expected at least one SQL result");
        SqlResult firstResult = execResp.getData().getResults().get(0);
        if (firstResult.getActualInstance() instanceof SqlResultSet resultSet) {
            assertNotNull(resultSet.getColumns());
            assertNotNull(resultSet.getRows());
            assertFalse(resultSet.getRows().isEmpty());
        }
    }

    private static DataSourceSummary resolveTargetDataSource(CloudDmClient client) throws Exception {
        String configuredId = readConfig("clouddm.test.dataSourceId", "CLOUDDM_TEST_DATASOURCE_ID", null);
        var all = client.dataSources().listDataSources(new ListDataSourcesRequest().pageNumber(1).pageSize(50)).getData().getItems();
        if (configuredId != null) {
            long targetId = Long.parseLong(configuredId);
            return all.stream()
                    .filter(ds -> Long.valueOf(targetId).equals(ds.getDataSourceId()))
                    .findFirst()
                    .orElseThrow(() -> new AssertionError("Configured CLOUDDM_TEST_DATASOURCE_ID not found: " + targetId));
        }
        // Prefer the first reachable data source that returns namespaces.
        for (DataSourceSummary ds : all) {
            try {
                var conn = client.dataSources().testConnection(new DataSourceByIdRequest().dataSourceId(ds.getDataSourceId()));
                if (Boolean.TRUE.equals(conn.getData().getSuccess())) {
                    var ns = client.metadata().listNamespaces(new ListNamespacesRequest()
                            .dataSourceId(ds.getDataSourceId())
                            .namespacePath(Collections.emptyList()));
                    if (ns.getData() != null && !ns.getData().isEmpty()) {
                        return ds;
                    }
                }
            } catch (CloudDmApiException ignored) {
                // Try the next visible data source.
            }
        }
        return all.isEmpty() ? null : all.get(0);
    }

    private static List<List<String>> resolveLeafNamespaces(CloudDmClient client, long dataSourceId, int expectedDepth)
            throws Exception {
        String configuredPath = readConfig("clouddm.test.namespacePath", "CLOUDDM_TEST_NAMESPACE_PATH", null);
        if (configuredPath != null) {
            List<String> segments = Arrays.stream(configuredPath.split(","))
                    .map(String::trim)
                    .filter(s -> !s.isEmpty())
                    .toList();
            // Still exercise listNamespaces at root.
            var rootResp = client.metadata().listNamespaces(new ListNamespacesRequest()
                    .dataSourceId(dataSourceId)
                    .namespacePath(Collections.emptyList()));
            assertEquals(ListNamespacesResponse.CodeEnum.OK, rootResp.getCode());
            return List.of(segments);
        }

        // 1. listNamespaces at root
        var rootResp = client.metadata().listNamespaces(new ListNamespacesRequest()
                .dataSourceId(dataSourceId)
                .namespacePath(Collections.emptyList()));
        assertEquals(ListNamespacesResponse.CodeEnum.OK, rootResp.getCode());
        List<Namespace> current = rootResp.getData();
        if (current == null || current.isEmpty()) {
            return Collections.emptyList();
        }

        List<List<String>> frontier = new ArrayList<>();
        for (Namespace ns : current) {
            frontier.add(ns.getNamespacePath());
        }

        for (int depth = 1; depth < expectedDepth; depth++) {
            List<List<String>> nextLevel = new ArrayList<>();
            for (List<String> path : frontier) {
                if (nextLevel.size() >= 20) {
                    break;
                }
                var childResp = client.metadata().listNamespaces(new ListNamespacesRequest()
                        .dataSourceId(dataSourceId)
                        .namespacePath(path));
                assertEquals(ListNamespacesResponse.CodeEnum.OK, childResp.getCode());
                if (childResp.getData() != null) {
                    for (Namespace child : childResp.getData()) {
                        nextLevel.add(child.getNamespacePath());
                    }
                }
            }
            if (nextLevel.isEmpty()) {
                break;
            }
            frontier = nextLevel;
        }
        return frontier;
    }
}
