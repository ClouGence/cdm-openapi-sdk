import { isLosslessNumber, isSafeNumber, LosslessNumber, parse, stringify } from 'lossless-json';

// V1 request IDs are top-level properties of the JSON body.
const REQUEST_ID_FIELDS = ['dataSourceId', 'envId', 'clusterId', 'roleId'];
const INT64_FIELDS = new Set([...REQUEST_ID_FIELDS, 'affectedRows']);
const MAX_INT64 = 9223372036854775807n;

export function encodeRequestBody(text: string): string {
    const body: unknown = parse(text);
    if (typeof body !== 'object' || body === null || Array.isArray(body)) {
        throw new TypeError('CloudDM requests require a JSON object body.');
    }

    const properties = body as Record<string, unknown>;
    for (const field of REQUEST_ID_FIELDS) {
        if (Object.hasOwn(properties, field)) {
            const id = properties[field];
            if (typeof id !== 'string' || !/^[1-9][0-9]{0,18}$/.test(id) || BigInt(id) > MAX_INT64) {
                throw new TypeError(`${field} must be a positive int64 decimal string.`);
            }
            properties[field] = new LosslessNumber(id);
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
