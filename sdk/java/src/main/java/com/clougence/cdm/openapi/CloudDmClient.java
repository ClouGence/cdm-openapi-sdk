package com.clougence.cdm.openapi;

import java.util.Collections;
import java.util.Objects;

import com.clougence.cdm.openapi.api.*;
import com.clougence.cdm.openapi.model.*;

/** Client for authenticated requests to a CloudDM OpenAPI instance. */
public final class CloudDmClient {
    private final ApiClient      apiClient;
    private final DataSourcesApi dataSources;
    private final MetadataApi    metadata;
    private final DataApi        data;
    private final AccountsApi    accounts;
    private final RolesApi       roles;

    /**
     * Creates a client for a CloudDM installation.
     *
     * @param baseUrl installation URL, including any application context path
     * @param accessKeyId access key ID of the calling subaccount
     * @param secretKey secret key of the calling subaccount
     */
    public CloudDmClient(String baseUrl, String accessKeyId, String secretKey){
        apiClient = new CloudDmApiClient(baseUrl, accessKeyId, secretKey);
        dataSources = new DataSourcesApi(apiClient);
        metadata = new MetadataApi(apiClient);
        data = new DataApi(apiClient);
        accounts = new AccountsApi(apiClient);
        roles = new RolesApi(apiClient);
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

    /** @return operations for roles, role auth labels, and role resource scopes */
    public RolesApi roles() {
        return roles;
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
     * Lists available role auth labels using an empty JSON object.
     *
     * @return available role auth label definitions
     * @throws ApiException if the request fails
     */
    public ListRoleAuthLabelsResponse listRoleAuthLabels() throws ApiException {
        return roles.listRoleAuthLabels(Collections.emptyMap());
    }

    /**
     * Captures a create-subaccount request for explicit execution and replay with the same key and body.
     *
     * @param idempotencyKey stable key for this write
     * @param request subaccount to create
     * @return the prepared write
     * @throws ApiException if the request cannot be prepared
     */
    public PreparedWrite<CreateSubAccountResponse> prepareCreateSubAccount(String idempotencyKey, CreateSubAccountRequest request) throws ApiException {
        Objects.requireNonNull(idempotencyKey, "idempotencyKey");
        Objects.requireNonNull(request, "request");
        return new PreparedWrite<>(apiClient, accounts.createSubAccountCall(idempotencyKey, request, null), CreateSubAccountResponse.class);
    }

    /**
     * Captures a create-role request for explicit execution and replay with the same key and body.
     *
     * @param idempotencyKey stable key for this write
     * @param request role to create
     * @return the prepared write
     * @throws ApiException if the request cannot be prepared
     */
    public PreparedWrite<CreateRoleResponse> prepareCreateRole(String idempotencyKey, CreateRoleRequest request) throws ApiException {
        Objects.requireNonNull(idempotencyKey, "idempotencyKey");
        Objects.requireNonNull(request, "request");
        return new PreparedWrite<>(apiClient, roles.createRoleCall(idempotencyKey, request, null), CreateRoleResponse.class);
    }
}
