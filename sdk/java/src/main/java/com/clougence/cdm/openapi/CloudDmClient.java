package com.clougence.cdm.openapi;

import com.clougence.cdm.openapi.api.AccountsApi;
import com.clougence.cdm.openapi.api.DataApi;
import com.clougence.cdm.openapi.api.DataSourcesApi;
import com.clougence.cdm.openapi.api.MetadataApi;
import com.clougence.cdm.openapi.model.CreateSubAccountRequest;
import com.clougence.cdm.openapi.model.CreateSubAccountResponse;
import com.clougence.cdm.openapi.model.ListDataSourceTypesResponse;
import java.util.Collections;
import java.util.Objects;

/** Client for authenticated requests to a CloudDM OpenAPI instance. */
public final class CloudDmClient {
    private final ApiClient apiClient;
    private final DataSourcesApi dataSources;
    private final MetadataApi metadata;
    private final DataApi data;
    private final AccountsApi accounts;

    /**
     * Creates a client for a CloudDM installation.
     *
     * @param baseUrl installation URL, including any application context path
     * @param accessKeyId access key ID of the calling subaccount
     * @param secretKey secret key of the calling subaccount
     */
    public CloudDmClient(String baseUrl, String accessKeyId, String secretKey) {
        apiClient = new CloudDmApiClient(baseUrl, accessKeyId, secretKey);
        dataSources = new DataSourcesApi(apiClient);
        metadata = new MetadataApi(apiClient);
        data = new DataApi(apiClient);
        accounts = new AccountsApi(apiClient);
    }

    /** @return operations for environments, clusters, and data sources */
    public DataSourcesApi dataSources() {
        return dataSources;
    }

    /** @return operations for namespaces, tables, and views */
    public MetadataApi metadata() {
        return metadata;
    }

    /** @return SQL operations */
    public DataApi data() {
        return data;
    }

    /** @return operations for subaccounts and assignable roles */
    public AccountsApi accounts() {
        return accounts;
    }

    /**
     * Lists supported data source types using an empty JSON object.
     *
     * @return data source types and their capabilities
     * @throws ApiException if the request fails
     */
    public ListDataSourceTypesResponse listDataSourceTypes() throws ApiException {
        return dataSources.listDataSourceTypes(Collections.emptyMap());
    }

    /**
     * Captures a create-subaccount request for explicit execution and replay with the same key and body.
     *
     * @param idempotencyKey stable key for this write
     * @param request subaccount to create
     * @return the prepared write
     * @throws ApiException if the request cannot be prepared
     */
    public PreparedWrite<CreateSubAccountResponse> prepareCreateSubAccount(
            String idempotencyKey, CreateSubAccountRequest request) throws ApiException {
        Objects.requireNonNull(idempotencyKey, "idempotencyKey");
        Objects.requireNonNull(request, "request");
        return new PreparedWrite<>(apiClient, accounts.createSubAccountCall(idempotencyKey, request, null),
                CreateSubAccountResponse.class);
    }
}
