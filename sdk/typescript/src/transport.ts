import { createHash, createHmac, randomUUID } from 'node:crypto';
import { Configuration } from '../generated/src/runtime';
import { decodeResponseBody, encodeRequestBody } from './json';

const SIGNATURE_METHOD = 'HmacSHA256';
const VISIBLE_ASCII = /^[!-~]{1,128}$/;

export class CloudDmApiException extends Error {
    readonly statusCode: number;
    readonly headers: Headers;
    readonly body: string | undefined;
    readonly requestId: string | undefined;
    readonly errorCode: string | undefined;
    readonly serverMessage: string | undefined;

    constructor(response: Response, body: string | undefined) {
        const envelope = errorEnvelope(body);
        const requestId = textField(envelope, 'requestId');
        const errorCode = textField(envelope, 'code');
        super(`CloudDM HTTP ${response.status}${errorCode ? ` ${errorCode}` : ''}${requestId ? ` (requestId ${requestId})` : ''}`);
        this.name = 'CloudDmApiException';
        this.statusCode = response.status;
        this.headers = response.headers;
        this.body = body;
        this.requestId = requestId;
        this.errorCode = errorCode;
        this.serverMessage = textField(envelope, 'msg');
    }
}

function errorEnvelope(body: string | undefined): Record<string, unknown> {
    if (body) {
        try {
            const value: unknown = JSON.parse(body);
            if (typeof value === 'object' && value !== null && !Array.isArray(value)) {
                return value as Record<string, unknown>;
            }
        } catch {
            // A proxy may return a non-JSON error body.
        }
    }
    return {};
}

function textField(envelope: Record<string, unknown>, key: string): string | undefined {
    const value = envelope[key];
    return typeof value === 'string' ? value : undefined;
}

export function validateIdempotencyKey(key: unknown): void {
    if (typeof key !== 'string' || !VISIBLE_ASCII.test(key)) {
        throw new TypeError('Idempotency-Key must contain 1 to 128 visible ASCII characters.');
    }
}

function requestHeaders(init: RequestInit['headers']): Headers {
    const entries = init instanceof Headers || Array.isArray(init) ? init : Object.entries(init ?? {});
    for (const [name, value] of entries) {
        if (name.toLowerCase() === 'idempotency-key') {
            validateIdempotencyKey(value);
        }
    }
    return new Headers(init);
}

function withLosslessJson(response: Response, path: string): Response {
    const clone = response.clone.bind(response);
    return Object.defineProperties(response, {
        json: { configurable: true, value: async () => decodeResponseBody(await response.text(), path) },
        clone: { configurable: true, value: () => withLosslessJson(clone(), path) },
    });
}

export function createConfiguration(baseUrl: string, accessKeyId: string, secretKey: string): Configuration {
    const base = new URL(baseUrl);
    if (!['http:', 'https:'].includes(base.protocol) || base.username || base.password || base.search || base.hash) {
        throw new TypeError('The CloudDM base URL must be an HTTP(S) installation URL.');
    }
    if (typeof accessKeyId !== 'string' || !VISIBLE_ASCII.test(accessKeyId)) {
        throw new TypeError('The access key ID must contain 1 to 128 visible ASCII characters.');
    }
    if (typeof secretKey !== 'string' || !secretKey.trim()) {
        throw new TypeError('The secret key is required.');
    }
    const contextPath = base.pathname.replace(/\/+$/, '');

    return new Configuration({
        basePath: `${base.origin}${contextPath}`,
        fetchApi: async (input, init) => {
            if (init?.method !== 'POST' || typeof init.body !== 'string') {
                throw new TypeError('CloudDM requests require a POST with a JSON body.');
            }
            const url = new URL(input);
            if (url.origin !== base.origin || !url.pathname.startsWith(`${contextPath}/api/open/v1/`)
                    || url.username || url.password || url.hash) {
                throw new TypeError('Request URL is outside the CloudDM OpenAPI base URL.');
            }

            const body = encodeRequestBody(init.body);
            const headers = requestHeaders(init.headers);
            const key = headers.get('Idempotency-Key');
            if (key !== null) {
                validateIdempotencyKey(key);
            }
            const timestamp = new Date().toISOString();
            const nonce = randomUUID();
            const canonical = [
                'POST', url.pathname.slice(contextPath.length), url.search.slice(1), accessKeyId,
                SIGNATURE_METHOD, timestamp, nonce, key ?? '', createHash('sha256').update(body).digest('hex'),
            ].join('\n');
            headers.set('Content-Type', 'application/json');
            headers.set('AccessKeyId', accessKeyId);
            headers.set('SignatureMethod', SIGNATURE_METHOD);
            headers.set('Timestamp', timestamp);
            headers.set('SignatureNonce', nonce);
            headers.set('Signature', createHmac('sha256', secretKey).update(canonical).digest('base64'));

            return fetch(url, {
                ...init, headers, body, redirect: 'manual', signal: init.signal ?? AbortSignal.timeout(30_000),
            });
        },
        middleware: [{
            post: async ({ response, url }) => {
                if (!response.ok) {
                    const body = await response.text().catch(() => undefined);
                    throw new CloudDmApiException(response, body);
                }
                return withLosslessJson(response, new URL(url).pathname.slice(contextPath.length));
            },
        }],
    });
}
