import type { LosslessNumber } from 'lossless-json';
import { AccountsApi, DataApi, DataSourcesApi, MetadataApi, RolesApi } from '../generated/src/apis';
import type {
    CreateRoleRequest, CreateRoleResponse, CreateSubAccountRequest, CreateSubAccountResponse, ExecuteOperationResponse,
    ListDataSourceTypesResponse, ListRoleAuthLabelsResponse, SqlResultSet, SqlUpdateCount,
} from '../generated/src/models';
import type { ApiResponse } from '../generated/src/runtime';
import { createConfiguration, validateIdempotencyKey } from './transport';

export type SqlCell = string | boolean | null | LosslessNumber;

type SqlResult = (Omit<SqlResultSet, 'rows'> & { rows: SqlCell[][] }) | SqlUpdateCount;
type SqlResponse = Omit<ExecuteOperationResponse, 'data'> & {
    data: { results: SqlResult[] };
};

interface CloudDmDataApi extends DataApi {
    executeOperation(...args: Parameters<DataApi['executeOperation']>): Promise<SqlResponse>;
    executeOperationRaw(...args: Parameters<DataApi['executeOperationRaw']>): Promise<ApiResponse<SqlResponse>>;
}

export interface PreparedWrite<T> {
    readonly idempotencyKey: string;
    execute(): Promise<ApiResponse<T>>;
}

export class CloudDmClient {
    readonly dataSources: DataSourcesApi;
    readonly metadata: MetadataApi;
    readonly data: CloudDmDataApi;
    readonly accounts: AccountsApi;
    readonly roles: RolesApi;

    constructor(baseUrl: string, accessKeyId: string, secretKey: string) {
        const configuration = createConfiguration(baseUrl, accessKeyId, secretKey);
        this.dataSources = new DataSourcesApi(configuration);
        this.metadata = new MetadataApi(configuration);
        this.data = new DataApi(configuration);
        this.accounts = new AccountsApi(configuration);
        this.roles = new RolesApi(configuration);
    }

    listDataSourceTypes(): Promise<ListDataSourceTypesResponse> {
        return this.dataSources.listDataSourceTypes({ body: {} });
    }

    listRoleAuthLabels(): Promise<ListRoleAuthLabelsResponse> {
        return this.roles.listRoleAuthLabels({ body: {} });
    }

    /** Capture a subaccount write for explicit replay with the same key and body. */
    prepareCreateSubAccount(idempotencyKey: string, request: CreateSubAccountRequest): PreparedWrite<CreateSubAccountResponse> {
        validateIdempotencyKey(idempotencyKey);
        const snapshot = structuredClone(request);
        return Object.freeze({
            idempotencyKey,
            execute: () => this.accounts.createSubAccountRaw({ idempotencyKey, createSubAccountRequest: snapshot }),
        });
    }

    /** Capture a custom role write for explicit replay with the same key and body. */
    prepareCreateRole(idempotencyKey: string, request: CreateRoleRequest): PreparedWrite<CreateRoleResponse> {
        validateIdempotencyKey(idempotencyKey);
        const snapshot = structuredClone(request);
        return Object.freeze({
            idempotencyKey,
            execute: () => this.roles.createRoleRaw({ idempotencyKey, createRoleRequest: snapshot }),
        });
    }
}
