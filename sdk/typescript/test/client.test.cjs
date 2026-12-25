const assert = require('node:assert/strict');
const { createHash, createHmac } = require('node:crypto');
const { once } = require('node:events');
const { createServer } = require('node:http');
const { test } = require('node:test');
const { CloudDmApiException, CloudDmClient, FetchError, isLosslessNumber } = require('..');

const CONTEXT = '/console';
const ACCESS_KEY = 'fixture-access-key';
const SECRET_KEY = 'fixture-secret-测试';
const TYPES_PATH = '/api/open/v1/datasource/listDataSourceTypes';
const SOURCES_PATH = '/api/open/v1/datasource/listDataSources';
const SOURCE_PATH = '/api/open/v1/datasource/getDataSource';
const TABLES_PATH = '/api/open/v1/metadata/listTables';
const CREATE_PATH = '/api/open/v1/account/createSubAccount';
const ROLE_LABELS_PATH = '/api/open/v1/role/listRoleAuthLabels';
const CREATE_ROLE_PATH = '/api/open/v1/role/createRole';
const GET_ROLE_PATH = '/api/open/v1/role/getRole';
const SQL_PATH = '/api/open/v1/data/executeOperation';
const MAX_ID = '9223372036854775807';
const ABOVE_SAFE_ID = '9007199254740993';
const SOURCE = `{"dataSourceId":${MAX_ID},"instanceId":"instance","instanceDesc":"Sample",
    "dataSourceType":"MySQL","envId":null,"lifeCycleState":"CREATED"}`;
const SQL_RESULTS = `{"results":[
    {"type":"RESULT_SET","columns":[{"name":"big","type":"BIGINT"},{"name":"fraction","type":"DECIMAL"},
    {"name":"fraction_text","type":"DECIMAL"},{"name":"missing","type":"VARCHAR"}],
    "rows":[[92233720368547758081234,0.1234567890123456789,"0.1234567890123456789",null]],
    "truncated":false},{"type":"UPDATE_COUNT","affectedRows":${MAX_ID}}]}`;

async function withFixture(t) {
    const requests = [];
    const writes = new Map();
    const fixture = { requests, writes, sqlFailure: undefined };
    const server = createServer(async (request, response) => {
        const chunks = [];
        for await (const chunk of request) {
            chunks.push(chunk);
        }
        const bytes = Buffer.concat(chunks);
        const { method, url, headers } = request;
        requests.push({ method, url, headers, bytes });
        const path = new URL(url, 'http://localhost').pathname.slice(CONTEXT.length);
        response.setHeader('Connection', 'close');
        response.setHeader('Content-Type', 'application/json');

        const reply = (status, requestId, data, code = 'OK', message = 'ok') => {
            response.statusCode = status;
            response.end(`{"requestId":${JSON.stringify(requestId)},"code":${JSON.stringify(code)},
                "msg":${JSON.stringify(message)},"data":${data}}`);
        };
        switch (path) {
            case TYPES_PATH:
                return reply(200, 'types', '[{"dataSourceType":"MySQL","operations":[],"namespaceLevels":["SCHEMA"]}]');
            case SOURCES_PATH:
                return reply(200, 'sources', `{"total":1,"items":[${SOURCE}]}`);
            case SOURCE_PATH:
                return reply(200, 'source', SOURCE);
            case TABLES_PATH:
                return reply(200, 'tables', `{"total":${MAX_ID},"items":[]}`);
            case SQL_PATH:
                if (fixture.sqlFailure) {
                    response.writeHead(fixture.sqlFailure.status, fixture.sqlFailure.headers);
                    return response.end('<html>proxy response</html>');
                }
                return reply(200, 'query', SQL_RESULTS);
            case CREATE_PATH: {
                const key = headers['idempotency-key'];
                const body = bytes.toString('utf8');
                if (writes.has(key) && writes.get(key) !== body) {
                    return reply(409, 'request-conflict', 'null', 'STATE_CONFLICT',
                        'Idempotency key conflicts with the request.');
                }
                writes.set(key, body);
                return reply(201, 'created',
                    `{"uid":"fixture-uid","account":"fixture-user","roleId":${MAX_ID},"enabled":true}`);
            }
            case ROLE_LABELS_PATH:
                return reply(200, 'labels',
                    '[{"key":"RDP_DS_MANAGE","category":"CAT_RDP_DS","include":["RDP_DS_READ"],"mustSelectAndReadOnly":false}]');
            case CREATE_ROLE_PATH:
                return reply(201, 'role-created', `{"roleId":${MAX_ID},"roleName":"analyst","innerTag":false}`);
            case GET_ROLE_PATH:
                return reply(200, 'role-detail',
                    `{"roleId":${MAX_ID},"roleName":"analyst","innerTag":false,"authLabelList":["DM_QUERY_CONSOLE"],`
                    + `"roleResPaths":[{"envId":${ABOVE_SAFE_ID}},{"dsId":${MAX_ID},"path":["sales","orders"]}]}`);
            default:
                return reply(404, 'missing', 'null', 'NOT_FOUND');
        }
    });

    const listening = once(server, 'listening');
    server.listen(0, '127.0.0.1');
    await listening;
    t.after(() => new Promise((resolve, reject) => server.close((error) => error ? reject(error) : resolve())));
    fixture.client = new CloudDmClient(`http://127.0.0.1:${server.address().port}${CONTEXT}/`, ACCESS_KEY, SECRET_KEY);
    return fixture;
}

function verifySignature({ method, url, headers, bytes }) {
    assert.equal(method, 'POST');
    assert.ok(url.startsWith(CONTEXT + '/api/open/v1/'));
    assert.equal(headers.accesskeyid, ACCESS_KEY);
    assert.equal(headers.signaturemethod, 'HmacSHA256');
    assert.equal(headers['content-type'], 'application/json');
    assert.ok(Math.abs(Date.now() - Date.parse(headers.timestamp)) < 5 * 60_000);
    assert.ok(headers.signaturenonce);

    const [path, rawQuery = ''] = url.split('?');
    const digest = createHash('sha256').update(bytes).digest('hex');
    const canonical = [
        method, path.slice(CONTEXT.length), rawQuery, ACCESS_KEY, 'HmacSHA256',
        headers.timestamp, headers.signaturenonce, headers['idempotency-key'] ?? '', digest,
    ].join('\n');
    assert.equal(headers.signature, createHmac('sha256', SECRET_KEY).update(canonical).digest('base64'));
}

test('signs JSON and raw query bytes and round-trips int64 IDs', async (t) => {
    const { client, requests } = await withFixture(t);
    assert.equal((await client.listDataSourceTypes()).data[0].dataSourceType, 'MySQL');
    assert.equal(requests[0].bytes.toString(), '{}');

    const { data: page } = await client.dataSources.listDataSources({
        listDataSourcesRequest: { pageNumber: 1, pageSize: 20, envId: ABOVE_SAFE_ID },
    });
    assert.equal(page.total, 1);
    assert.equal(page.items[0].dataSourceId, MAX_ID);
    assert.equal(page.items[0].envId, null);
    assert.equal(requests[1].bytes.toString(), `{"pageNumber":1,"pageSize":20,"envId":${ABOVE_SAFE_ID}}`);

    const { data: source } = await client.dataSources.getDataSource({
        dataSourceByIdRequest: { dataSourceId: page.items[0].dataSourceId },
    });
    assert.equal(source.dataSourceId, MAX_ID);
    assert.equal(source.host, undefined);
    assert.equal(requests[2].bytes.toString(), `{"dataSourceId":${MAX_ID}}`);

    const { data: tables } = await client.metadata.listTables({
        listTablesRequest: { dataSourceId: MAX_ID, namespacePath: ['sample'], pageNumber: 1, pageSize: 20 },
    });
    assert.equal(tables.total, MAX_ID);

    const query = 'hint=a%2Bb%20%2f&hint=second';
    const api = client.dataSources.withPreMiddleware(async ({ url, init }) => ({ url: `${url}?${query}`, init }));
    await api.listDataSourceTypes({ body: {} });
    assert.ok(requests[4].url.endsWith('?' + query));

    for (const dataSourceId of [Number(ABOVE_SAFE_ID), '9223372036854775808']) {
        await assert.rejects(client.dataSources.getDataSource({ dataSourceByIdRequest: { dataSourceId } }),
            (error) => error instanceof FetchError && /positive int64 decimal string/.test(error.cause.message));
    }
    assert.equal(requests.length, 5);
    requests.forEach(verifySignature);
});

const sqlRequest = {
    executeOperationRequest: { dataSourceId: MAX_ID, namespacePath: ['sample'], sql: 'SELECT 0.1234567890123456789' },
};

test('keeps SQL integers and decimals exact in result sets and update counts', async (t) => {
    const { client, requests } = await withFixture(t);
    const reply = await client.data.executeOperationRaw(sqlRequest);
    const decoded = await reply.raw.clone().json();
    assert.equal(decoded.data.results[0].rows[0][1].toString(), '0.1234567890123456789');

    const [resultSet, updateCount] = (await reply.value()).data.results;
    assert.equal(resultSet.type, 'RESULT_SET');
    const [integer, fraction, fractionText, empty] = resultSet.rows[0];
    assert.ok(isLosslessNumber(integer));
    assert.ok(isLosslessNumber(fraction));
    assert.equal(integer.toString(), '92233720368547758081234');
    assert.equal(fraction.toString(), '0.1234567890123456789');
    assert.equal(fractionText, '0.1234567890123456789');
    assert.equal(empty, null);
    assert.equal(resultSet.truncated, false);
    assert.equal(updateCount.type, 'UPDATE_COUNT');
    assert.equal(updateCount.affectedRows, MAX_ID);
    assert.equal(requests[0].bytes.toString(),
        `{"dataSourceId":${MAX_ID},"namespacePath":["sample"],"sql":"SELECT 0.1234567890123456789"}`);
    assert.equal(requests.length, 1);
    verifySignature(requests[0]);
});

test('replays the captured write with fresh signing headers and parses conflicts', async (t) => {
    const { client, requests, writes } = await withFixture(t);
    const createSubAccountRequest = {
        account: 'fixture-user', userName: '测试用户', roleId: MAX_ID, initialPassword: 'fixture-password',
    };
    const idempotencyKey = 'fixture-key';
    const write = client.prepareCreateSubAccount(idempotencyKey, createSubAccountRequest);
    const first = await write.execute();
    createSubAccountRequest.userName = 'Changed after preparing the write';
    const replay = await write.execute();

    const created = await first.value();
    assert.equal(write.idempotencyKey, idempotencyKey);
    assert.equal(first.raw.status, 201);
    assert.equal(replay.raw.status, 201);
    assert.equal(created.data.roleId, MAX_ID);
    assert.deepEqual(await replay.value(), created);
    assert.equal(writes.size, 1);
    assert.deepEqual(requests[0].bytes, requests[1].bytes);
    assert.ok(requests[0].bytes.toString().includes(`"roleId":${MAX_ID}`));
    assert.ok(requests[0].bytes.toString().includes('"userName":"测试用户"'));
    assert.notEqual(requests[0].headers.signaturenonce, requests[1].headers.signaturenonce);
    assert.notEqual(requests[0].headers.signature, requests[1].headers.signature);

    await assert.rejects(client.accounts.createSubAccount({ idempotencyKey, createSubAccountRequest }), (error) => {
        assert.ok(error instanceof CloudDmApiException);
        assert.equal(error.statusCode, 409);
        assert.equal(error.errorCode, 'STATE_CONFLICT');
        assert.equal(error.requestId, 'request-conflict');
        assert.equal(error.serverMessage, 'Idempotency key conflicts with the request.');
        return true;
    });
    await assert.rejects(client.accounts.createSubAccount({
        idempotencyKey: ' invalid ',
        createSubAccountRequest,
    }), (error) => error instanceof FetchError && /visible ASCII/.test(error.cause.message));
    assert.equal(requests.length, 3);
    for (const request of requests) {
        assert.equal(request.headers['idempotency-key'], idempotencyKey);
        verifySignature(request);
    }
});

test('preserves proxy errors and does not resend or redirect a SQL request', async (t) => {
    const fixture = await withFixture(t);
    fixture.sqlFailure = { status: 503, headers: { 'Retry-After': '0', 'Content-Type': 'text/html' } };
    await assert.rejects(fixture.client.data.executeOperation(sqlRequest), (error) => {
        assert.ok(error instanceof CloudDmApiException);
        assert.equal(error.statusCode, 503);
        assert.equal(error.errorCode, undefined);
        assert.equal(error.requestId, undefined);
        assert.equal(error.body, '<html>proxy response</html>');
        assert.equal(error.headers.get('Retry-After'), '0');
        return true;
    });
    assert.equal(fixture.requests.length, 1);

    fixture.sqlFailure = { status: 307, headers: { Location: CONTEXT + TYPES_PATH } };
    await assert.rejects(fixture.client.data.executeOperation(sqlRequest), {
        name: 'CloudDmApiException', statusCode: 307,
    });
    assert.equal(fixture.requests.length, 2);
    fixture.requests.forEach(verifySignature);
});

test('manages roles and round-trips int64 IDs in roleResPaths', async (t) => {
    const { client, requests } = await withFixture(t);
    assert.equal((await client.listRoleAuthLabels()).data[0].key, 'RDP_DS_MANAGE');
    assert.equal(requests[0].bytes.toString(), '{}');

    const createRoleRequest = {
        roleName: 'analyst',
        authLabelList: ['DM_QUERY_CONSOLE'],
        roleResPaths: [{ envId: ABOVE_SAFE_ID }, { dsId: MAX_ID, path: ['sales', 'orders'] }],
    };
    const write = client.prepareCreateRole('role-key', createRoleRequest);
    const first = await write.execute();
    createRoleRequest.roleName = 'changed-after-prepare';
    const replay = await write.execute();
    assert.equal(first.raw.status, 201);
    assert.equal(replay.raw.status, 201);
    assert.equal((await first.value()).data.roleId, MAX_ID);
    assert.deepEqual(requests[1].bytes, requests[2].bytes);
    assert.ok(requests[1].bytes.toString().includes(`"envId":${ABOVE_SAFE_ID}`));
    assert.ok(requests[1].bytes.toString().includes(`"dsId":${MAX_ID}`));

    const { data: detail } = await client.roles.getRole({ roleByIdRequest: { roleId: MAX_ID } });
    assert.equal(detail.roleId, MAX_ID);
    assert.equal(detail.roleResPaths[0].envId, ABOVE_SAFE_ID);
    assert.equal(detail.roleResPaths[1].dsId, MAX_ID);
    assert.deepEqual(detail.roleResPaths[1].path, ['sales', 'orders']);

    await assert.rejects(client.roles.createRole({
        idempotencyKey: 'bad-role-id',
        createRoleRequest: {
            roleName: 'bad',
            authLabelList: ['DM_QUERY_CONSOLE'],
            roleResPaths: [{ dsId: '9223372036854775808' }],
        },
    }), (error) => error instanceof FetchError && /positive int64 decimal string/.test(error.cause.message));

    assert.equal(requests.length, 4);
    requests.forEach(verifySignature);
});
