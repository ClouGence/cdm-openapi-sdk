import { isLosslessNumber, isSafeNumber, LosslessNumber, parse, stringify } from 'lossless-json';

// Top-level V1 request IDs and nested roleResPaths IDs.
const REQUEST_ID_FIELDS = ['dataSourceId', 'envId', 'clusterId', 'roleId'];
const ROLE_RES_PATH_ID_FIELDS = ['envId', 'dsId'];
const INT64_FIELDS = new Set([...REQUEST_ID_FIELDS, 'dsId', 'affectedRows']);
const MAX_INT64 = 9223372036854775807n;

function encodePositiveInt64(field: string, id: unknown): LosslessNumber {
    if (typeof id !== 'string' || !/^[1-9][0-9]{0,18}$/.test(id) || BigInt(id) > MAX_INT64) {
        throw new TypeError(`${field} must be a positive int64 decimal string.`);
    }
    return new LosslessNumber(id);
}

export function encodeRequestBody(text: string): string {
    const body: unknown = parse(text);
    if (typeof body !== 'object' || body === null || Array.isArray(body)) {
        throw new TypeError('CloudDM requests require a JSON object body.');
    }

    const properties = body as Record<string, unknown>;
    for (const field of REQUEST_ID_FIELDS) {
        if (Object.hasOwn(properties, field)) {
            properties[field] = encodePositiveInt64(field, properties[field]);
        }
    }
    if (Array.isArray(properties.roleResPaths)) {
        for (const entry of properties.roleResPaths) {
            if (typeof entry !== 'object' || entry === null || Array.isArray(entry)) {
                continue;
            }
            const record = entry as Record<string, unknown>;
            for (const field of ROLE_RES_PATH_ID_FIELDS) {
                if (Object.hasOwn(record, field) && record[field] !== null && record[field] !== undefined) {
                    record[field] = encodePositiveInt64(field, record[field]);
                }
            }
        }
    }
    return stringify(properties)!;
}

export function decodeResponseBody(text: string, path: string): unknown {
    const tablePage = path === '/api/open/v1/metadata/listTables';
    const sqlResponse = path === '/api/open/v1/data/executeOperation';
    return parse(text, (field, value) => {
        if (!isLosslessNumber(value)) {
            return value;
        }
        const decimal = value.toString();
        // Table pagination uses an int64 total. Other pagination totals are int32.
        if (INT64_FIELDS.has(field) || (field === 'total' && tablePage)) {
            return decimal;
        }
        return sqlResponse || !isSafeNumber(decimal) ? value : Number(decimal);
    });
}
