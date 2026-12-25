package com.clougence.cdm.openapi.integration;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;

import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;

import com.clougence.cdm.openapi.CloudDmClient;
import com.clougence.cdm.openapi.model.*;

/**
 * Live integration tests covering all 10 DataSources OpenAPI V1 endpoints:
 * listEnvironments, listClusters, listDataSourceTypes, getDataSourceConfigSpec,
 * listDataSources, getDataSource, createDataSource, updateDataSource, testConnection, deleteDataSource.
 */
class DataSourcesOpenApiIT extends OpenApiIntegrationTestSupport {

    @Test
    @Disabled(DISABLED_REASON)
    void listEnvironmentsClustersTypesConfigSpecAndDataSources() throws Exception {
        CloudDmClient client = createClient();

        // 1. listEnvironments
        var envResp = client.dataSources().listEnvironments(new PageRequest().pageNumber(1).pageSize(50));
        assertEquals(ListEnvironmentsResponse.CodeEnum.OK, envResp.getCode());
        assertNotNull(envResp.getRequestId());
        assertNotNull(envResp.getData());
        assertNotNull(envResp.getData().getItems());

        // 2. listClusters
        var clusterResp = client.dataSources().listClusters(new PageRequest().pageNumber(1).pageSize(50));
        assertEquals(ListClustersResponse.CodeEnum.OK, clusterResp.getCode());
        assertNotNull(clusterResp.getData());
        assertNotNull(clusterResp.getData().getItems());

        // 3. listDataSourceTypes
        var typesResp = client.listDataSourceTypes();
        assertEquals(ListDataSourceTypesResponse.CodeEnum.OK, typesResp.getCode());
        assertNotNull(typesResp.getData());
        assertFalse(typesResp.getData().isEmpty(), "Expected at least one supported data source type");

        // 4. getDataSourceConfigSpec
        String sampleType = typesResp.getData().get(0).getDataSourceType();
        var specRequest = new GetDataSourceConfigSpecRequest().dataSourceType(sampleType);
        if (!clusterResp.getData().getItems().isEmpty()) {
            specRequest.clusterId(clusterResp.getData().getItems().get(0).getClusterId());
        }
        var specResp = client.dataSources().getDataSourceConfigSpec(specRequest);
        assertEquals(GetDataSourceConfigSpecResponse.CodeEnum.OK, specResp.getCode());
        assertEquals(sampleType, specResp.getData().getDataSourceType());
        assertNotNull(specResp.getData().getFields());
        assertNotNull(specResp.getData().getSecurityTypes());

        // 5. listDataSources
        var dsPageResp = client.dataSources().listDataSources(new ListDataSourcesRequest().pageNumber(1).pageSize(50));
        assertEquals(ListDataSourcesResponse.CodeEnum.OK, dsPageResp.getCode());
        assertNotNull(dsPageResp.getData());
        assertNotNull(dsPageResp.getData().getItems());

        if (!dsPageResp.getData().getItems().isEmpty()) {
            DataSourceSummary firstDs = dsPageResp.getData().getItems().get(0);

            // Filtered listDataSources
            var filteredRequest = new ListDataSourcesRequest()
                    .pageNumber(1)
                    .pageSize(20)
                    .dataSourceType(firstDs.getDataSourceType());
            if (firstDs.getEnvId() != null) {
                filteredRequest.envId(firstDs.getEnvId());
            }
            var filteredResp = client.dataSources().listDataSources(filteredRequest);
            assertEquals(ListDataSourcesResponse.CodeEnum.OK, filteredResp.getCode());
            assertTrue(filteredResp.getData().getItems().stream()
                    .anyMatch(item -> firstDs.getDataSourceId().equals(item.getDataSourceId())));

            // 6. getDataSource
            var detailResp = client.dataSources().getDataSource(
                    new DataSourceByIdRequest().dataSourceId(firstDs.getDataSourceId()));
            assertEquals(GetDataSourceResponse.CodeEnum.OK, detailResp.getCode());
            assertEquals(firstDs.getDataSourceId(), detailResp.getData().getDataSourceId());
            assertEquals(firstDs.getDataSourceType(), detailResp.getData().getDataSourceType());

            // 7. testConnection
            var connResp = client.dataSources().testConnection(
                    new DataSourceByIdRequest().dataSourceId(firstDs.getDataSourceId()));
            assertEquals(TestConnectionResponse.CodeEnum.OK, connResp.getCode());
            assertNotNull(connResp.getData().getSuccess());
        }
    }

    @Test
    @Disabled(DISABLED_REASON)
    void createUpdateTestAndDeleteDataSourceLifecycle() throws Exception {
        CloudDmClient client = createClient();

        List<Environment> envs = client.dataSources()
                .listEnvironments(new PageRequest().pageNumber(1).pageSize(20))
                .getData()
                .getItems();
        assertFalse(envs.isEmpty(), "At least one environment is required to test createDataSource");
        Long envId = envs.get(0).getEnvId();

        List<ExecutionCluster> clusters = client.dataSources()
                .listClusters(new PageRequest().pageNumber(1).pageSize(20))
                .getData()
                .getItems();
        assertFalse(clusters.isEmpty(), "At least one execution cluster is required to test createDataSource");
        Long clusterId = clusters.get(0).getClusterId();

        DataSourceConfigSpec creatableSpec = findCreatableDataSourceSpec(client, clusterId);
        assertNotNull(creatableSpec, "Expected at least one data source type with createSupported=true and defaultDriver");

        String initialDesc = uniqueName("sdk_it_ds");
        String updatedDesc = initialDesc + "_updated";
        String createKey = uniqueKey("ds-create");

        CreateDataSourceRequest createReq = new CreateDataSourceRequest()
                .dataSourceType(creatableSpec.getDataSourceType())
                .envId(envId)
                .clusterId(clusterId)
                .instanceDesc(initialDesc)
                .host("127.0.0.1")
                .port(creatableSpec.getDefaultPort() != null ? creatableSpec.getDefaultPort() : 3306);

        DataSourceSecurityType securityType = pickSecurityType(creatableSpec);
        createReq.securityType(securityType);
        if (securityType == DataSourceSecurityType.ONLY_USER || securityType == DataSourceSecurityType.USER_PASSWD) {
            createReq.userName("sdk_it_user");
        }
        if (securityType == DataSourceSecurityType.USER_PASSWD) {
            createReq.password("SdkItPass123!");
        }

        Long createdId = null;
        try {
            // 8. createDataSource + idempotent replay
            var created = client.dataSources().createDataSource(createKey, createReq);
            assertEquals(CreateDataSourceResponse.CodeEnum.OK, created.getCode());
            createdId = created.getData().getDataSourceId();
            assertNotNull(createdId);
            assertEquals(CreatedDataSource.LifeCycleStateEnum.CREATED, created.getData().getLifeCycleState());

            var replayed = client.dataSources().createDataSource(createKey, createReq);
            assertEquals(createdId, replayed.getData().getDataSourceId());

            // Verify via getDataSource
            var fetched = client.dataSources().getDataSource(new DataSourceByIdRequest().dataSourceId(createdId));
            assertEquals(initialDesc, fetched.getData().getInstanceDesc());
            assertEquals(envId, fetched.getData().getEnvId());
            assertEquals(creatableSpec.getDataSourceType(), fetched.getData().getDataSourceType());

            // 9. updateDataSource (description update)
            var updated = client.dataSources().updateDataSource(
                    uniqueKey("ds-update"),
                    new UpdateDataSourceRequest().dataSourceId(createdId).instanceDesc(updatedDesc));
            assertEquals(UpdateDataSourceResponse.CodeEnum.OK, updated.getCode());
            assertEquals(createdId, updated.getData().getDataSourceId());

            var afterUpdate = client.dataSources().getDataSource(new DataSourceByIdRequest().dataSourceId(createdId));
            assertEquals(updatedDesc, afterUpdate.getData().getInstanceDesc());

            // testConnection on the created temporary data source
            var testConn = client.dataSources().testConnection(new DataSourceByIdRequest().dataSourceId(createdId));
            assertEquals(TestConnectionResponse.CodeEnum.OK, testConn.getCode());
            assertNotNull(testConn.getData().getSuccess());

            // 10. deleteDataSource + idempotent replay
            String deleteKey = uniqueKey("ds-delete");
            var deleted = client.dataSources().deleteDataSource(deleteKey, new DeleteDataSourceRequest().dataSourceId(createdId));
            assertEquals(DeleteDataSourceResponse.CodeEnum.OK, deleted.getCode());
            assertEquals(createdId, deleted.getData().getDataSourceId());
            assertEquals(DeletedDataSource.LifeCycleStateEnum.DELETED, deleted.getData().getLifeCycleState());

            var deleteReplay = client.dataSources().deleteDataSource(deleteKey, new DeleteDataSourceRequest().dataSourceId(createdId));
            assertEquals(createdId, deleteReplay.getData().getDataSourceId());

            Long deletedId = createdId;
            createdId = null;
            assertApiError(404, "NOT_FOUND",
                    () -> client.dataSources().getDataSource(new DataSourceByIdRequest().dataSourceId(deletedId)));
        } finally {
            if (createdId != null) {
                try {
                    client.dataSources().deleteDataSource(
                            uniqueKey("ds-cleanup"), new DeleteDataSourceRequest().dataSourceId(createdId));
                } catch (Exception ignored) {
                    // Best-effort cleanup if the test failed before deletion.
                }
            }
        }
    }

    private static DataSourceConfigSpec findCreatableDataSourceSpec(CloudDmClient client, Long clusterId) throws Exception {
        var types = client.listDataSourceTypes().getData();
        for (DataSourceType type : types) {
            if (type.getOperations() == null || !type.getOperations().contains("createDataSource")) {
                continue;
            }
            var spec = client.dataSources().getDataSourceConfigSpec(
                    new GetDataSourceConfigSpecRequest().dataSourceType(type.getDataSourceType()).clusterId(clusterId))
                    .getData();
            if (Boolean.TRUE.equals(spec.getCreateSupported()) && spec.getDefaultDriver() != null) {
                return spec;
            }
        }
        return null;
    }

    private static DataSourceSecurityType pickSecurityType(DataSourceConfigSpec spec) {
        if (spec.getDefaultSecurityType() != null) {
            return DataSourceSecurityType.fromValue(spec.getDefaultSecurityType());
        }
        if (spec.getSecurityTypes() != null && !spec.getSecurityTypes().isEmpty()) {
            return spec.getSecurityTypes().get(0);
        }
        return DataSourceSecurityType.USER_PASSWD;
    }
}
