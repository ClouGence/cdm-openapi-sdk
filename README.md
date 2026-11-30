# cdm-openapi-sdk

Java, Python, and TypeScript SDKs for the CloudDM OpenAPI.

## Generate the SDKs

Run the generator with JDK 17 or later, Bash, `curl`, and either `sha256sum` or `shasum`.

```sh
./scripts/generate.sh
```

The command validates `spec/openapi-v1.yaml` and generates all three SDKs with OpenAPI Generator 7.28.0. Each SDK's `generator.yaml` defines its generation settings. Regeneration replaces the three `generated/` directories after generation succeeds.

## Build an SDK

After generation, build any SDK independently with its own toolchain.

| SDK | Build command | Package output |
| --- | --- | --- |
| Java (Gradle Wrapper, JDK 17+) | `(cd sdk/java && ./gradlew build)` | `sdk/java/build/libs/` |
| Python (Python 3.11+ with `build` installed) | `python3 -m build sdk/python/generated` | `sdk/python/generated/dist/` |
| TypeScript (Node.js and npm) | `(cd sdk/typescript/generated && npm install && npm pack)` | `sdk/typescript/generated/*.tgz` |

## Use the SDKs

Set `CLOUDDM_BASE_URL` to your CloudDM installation URL, including any context path. For a local installation, use `http://127.0.0.1:8222`. Set `CLOUDDM_ACCESS_KEY_ID` and `CLOUDDM_SECRET_KEY` to the calling subaccount's credentials.

### Java

To use the SDK from this checkout, include its Gradle build in your application's `settings.gradle` after generating the sources.

```groovy
includeBuild('/path/to/cdm-openapi-sdk/sdk/java')
```

Declare the SDK dependency in the application's `build.gradle`.

```groovy
dependencies {
    implementation 'com.clougence:cdm-openapi-sdk:0.1.0'
}
```

Create a `CloudDmClient` with the installation URL and the calling subaccount's credentials. All four API groups returned by the client sign requests automatically.

```java
import com.clougence.cdm.openapi.CloudDmClient;
import com.clougence.cdm.openapi.model.ListDataSourcesRequest;

CloudDmClient client = new CloudDmClient(
        System.getenv("CLOUDDM_BASE_URL"),
        System.getenv("CLOUDDM_ACCESS_KEY_ID"),
        System.getenv("CLOUDDM_SECRET_KEY"));

var types = client.listDataSourceTypes().getData();
var page = client.dataSources().listDataSources(
        new ListDataSourcesRequest().pageNumber(1).pageSize(20)).getData();
```

The 21 V1 operations are available through these groups.

| Client method | Operations | Example |
| --- | ---: | --- |
| `dataSources()` | 10 | `listDataSources`, `getDataSource`, `createDataSource` |
| `metadata()` | 3 | `listNamespaces`, `listTables`, `getTable` |
| `data()` | 1 | `executeOperation` |
| `accounts()` | 7 | `listSubAccounts`, `createSubAccount`, `setSubAccountRole` |

For management writes, pass a stable `Idempotency-Key` to the API method. For a subaccount creation that may need replay, use `client.prepareCreateSubAccount(key, request)`. Each call to `execute()` sends the captured body with the same key and a fresh signature. The returned `ApiResponse` exposes the HTTP status and the CloudDM response envelope.

`CloudDmApiException` exposes the HTTP status, CloudDM error code, server message, and request ID for unsuccessful HTTP responses. Transport failures are reported as `ApiException`. Numeric SQL result cells returned by `client.data().executeOperation(...)` are represented as `BigDecimal`.

### Python

Build the wheel and install it into your Python 3.11 or later environment. Run this command from the SDK repository root.

```sh
python3 -m pip install sdk/python/generated/dist/cdm_openapi_sdk-0.1.0-py3-none-any.whl
```

The generated Python client accepts per-request signing headers in `Configuration.api_key`. This example signs `list_data_source_types` with the exact body `{}`.

```python
import base64
import hashlib
import hmac
import os
from datetime import datetime, timezone
from uuid import uuid4

from cdm_openapi_sdk import ApiClient, Configuration, DataSourcesApi

access_key_id = os.environ["CLOUDDM_ACCESS_KEY_ID"]
secret_key = os.environ["CLOUDDM_SECRET_KEY"]
method = "HmacSHA256"
timestamp = datetime.now(timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
nonce = str(uuid4())
path = "/api/open/v1/datasource/listDataSourceTypes"
body_digest = hashlib.sha256(b"{}").hexdigest()
message = "\n".join(("POST", path, "", access_key_id, method, timestamp, nonce, "", body_digest))
signature = base64.b64encode(hmac.digest(secret_key.encode("utf-8"), message.encode("utf-8"), "sha256"))

config = Configuration(
    host=os.environ["CLOUDDM_BASE_URL"].rstrip("/"),
    api_key={
        "AccessKeyId": access_key_id,
        "SignatureMethod": method,
        "Timestamp": timestamp,
        "SignatureNonce": nonce,
        "Signature": signature.decode("ascii"),
    },
)

with ApiClient(config) as client:
    print(DataSourcesApi(client).list_data_source_types(body={}).data)
```

### TypeScript for Node.js

Install the built npm package from your application's directory.

```sh
npm install /path/to/cdm-openapi-sdk/sdk/typescript/generated/clougence-cdm-openapi-sdk-0.1.0.tgz
```

The generated package includes TypeScript declarations. The following Node.js example supplies a fresh signature to `Configuration.apiKey` for a single `listDataSourceTypes` call with body `{}`.

```javascript
const { createHash, createHmac, randomUUID } = require('node:crypto');
const { Configuration, DataSourcesApi } = require('@clougence/cdm-openapi-sdk');

const accessKeyId = process.env.CLOUDDM_ACCESS_KEY_ID;
const method = 'HmacSHA256';
const timestamp = new Date().toISOString();
const nonce = randomUUID();
const path = '/api/open/v1/datasource/listDataSourceTypes';
const bodyDigest = createHash('sha256').update('{}').digest('hex');
const message = ['POST', path, '', accessKeyId, method, timestamp, nonce, '', bodyDigest].join('\n');
const signature = createHmac('sha256', process.env.CLOUDDM_SECRET_KEY).update(message).digest('base64');

const headers = {
    AccessKeyId: accessKeyId,
    SignatureMethod: method,
    Timestamp: timestamp,
    SignatureNonce: nonce,
    Signature: signature,
};
const config = new Configuration({
    basePath: process.env.CLOUDDM_BASE_URL.replace(/\/+$/, ''),
    apiKey: (name) => headers[name],
});

new DataSourcesApi(config).listDataSourceTypes({ body: {} })
    .then((response) => console.log(response.data))
    .catch((error) => {
        console.error(error);
        process.exitCode = 1;
    });
```

For other Python and TypeScript calls, compute the signature from the exact outgoing body, application path, raw query string, and any `Idempotency-Key`. Generate a fresh timestamp and nonce for each send. See the [V1 contract](spec/openapi-v1.yaml) for the signed field order and the management operations that require an idempotency key.
