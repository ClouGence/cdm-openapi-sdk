import type { LosslessNumber } from 'lossless-json';
import { AccountsApi, DataApi, DataSourcesApi, MetadataApi } from '../generated/src/apis';
import type {
    CreateSubAccountRequest, CreateSubAccountResponse, ExecuteOperationResponse, ListDataSourceTypesResponse,
    SqlResultSet, SqlUpdateCount,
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

    constructor(baseUrl: string, accessKeyId: string, secretKey: string) {
        const configuration = createConfiguration(baseUrl, accessKeyId, secretKey);
        this.dataSources = new DataSourcesApi(configuration);
        this.metadata = new MetadataApi(configuration);
        this.data = new DataApi(configuration);
        this.accounts = new AccountsApi(configuration);
    }

    listDataSourceTypes(): Promise<ListDataSourceTypesResponse> {
        return this.dataSources.listDataSourceTypes({ body: {} });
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
}
