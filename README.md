# cdm-openapi-sdk

Java, Python, and TypeScript SDKs for CloudDM OpenAPI. The clients sign requests automatically.

## Download

Use the table to find the SDK version for your open-cdm version. If your CloudDM release carries forward the same OpenAPI, use the most recent entry at or before your installed version.

| open-cdm version | SDK version |
| --- | --- |
| `4.9.0` | `0.1.0` |

Download the asset for your language and SDK version. Replace `<version>` in the installation examples with the version in the downloaded filename. [GitHub Releases](https://github.com/ClouGence/cdm-openapi-sdk/releases)

| SDK | Release asset |
| --- | --- |
| Java | `cdm-openapi-sdk-<version>.jar` |
| Python | `cdm_openapi_sdk-<version>-py3-none-any.whl` |
| TypeScript for Node.js | `clougence-cdm-openapi-sdk-<version>.tgz` |

## Connect to CloudDM

Set `CLOUDDM_BASE_URL` to your CloudDM installation URL, including any context path. Set `CLOUDDM_ACCESS_KEY_ID` and `CLOUDDM_SECRET_KEY` to the credentials of a subaccount authorized to call the OpenAPI.

## Java

Copy the downloaded JAR into your application's `libs/` directory. Add the JAR and its dependencies to your application's Gradle build.

```groovy
repositories {
    mavenCentral()
}

dependencies {
    implementation files('libs/cdm-openapi-sdk-<version>.jar')
    implementation 'com.google.code.findbugs:jsr305:3.0.2'
    implementation 'com.google.code.gson:gson:2.10.1'
    implementation 'com.squareup.okhttp3:okhttp:4.12.0'
    implementation 'org.openapitools:jackson-databind-nullable:0.2.13'

    runtimeOnly 'com.squareup.okhttp3:logging-interceptor:4.12.0'
    runtimeOnly 'io.gsonfire:gson-fire:1.9.0'
    runtimeOnly 'jakarta.ws.rs:jakarta.ws.rs-api:2.1.6'
    runtimeOnly 'org.apache.commons:commons-lang3:3.18.0'
}
```

```java
import com.clougence.cdm.openapi.ApiException;
import com.clougence.cdm.openapi.CloudDmClient;
import com.clougence.cdm.openapi.model.DataSourcePage;
import com.clougence.cdm.openapi.model.ListDataSourcesRequest;

public class Example {
    public static void main(String[] args) throws ApiException {
        CloudDmClient client = new CloudDmClient(
                System.getenv("CLOUDDM_BASE_URL"),
                System.getenv("CLOUDDM_ACCESS_KEY_ID"),
                System.getenv("CLOUDDM_SECRET_KEY"));

        DataSourcePage page = client.dataSources().listDataSources(
                new ListDataSourcesRequest().pageNumber(1).pageSize(20)).getData();
        System.out.println(page.getItems());
    }
}
```

SQL result cells sent as JSON numbers use `BigDecimal`. `CloudDmApiException` exposes the HTTP status, CloudDM error code, server message, and request ID.

## Python

Install the downloaded wheel in your application's Python 3.11 or later environment.

```sh
python3 -m pip install './cdm_openapi_sdk-<version>-py3-none-any.whl'
```

```python
import os

from cdm_openapi_sdk.client import CloudDmClient
from cdm_openapi_sdk.models import ListDataSourcesRequest

with CloudDmClient(
    os.environ["CLOUDDM_BASE_URL"],
    os.environ["CLOUDDM_ACCESS_KEY_ID"],
    os.environ["CLOUDDM_SECRET_KEY"],
) as client:
    page = client.data_sources.list_data_sources(
        ListDataSourcesRequest(page_number=1, page_size=20)
    ).data
    print(page.items)
```

SQL result cells sent as JSON numbers use `Decimal` for decimals and `int` for integers. `CloudDmApiException` exposes `status`, `error_code`, `server_message`, and `request_id`.

## TypeScript for Node.js

Use Node.js 22 or later. Install the downloaded tarball from your application's directory.

```sh
npm install './clougence-cdm-openapi-sdk-<version>.tgz'
```

```typescript
import { CloudDmClient } from '@clougence/cdm-openapi-sdk';

const client = new CloudDmClient(
    process.env.CLOUDDM_BASE_URL!,
    process.env.CLOUDDM_ACCESS_KEY_ID!,
    process.env.CLOUDDM_SECRET_KEY!,
);

async function main() {
    const { data: page } = await client.dataSources.listDataSources({
        listDataSourcesRequest: { pageNumber: 1, pageSize: 20 },
    });
    console.log(page.items);
}

main().catch((error) => {
    console.error(error);
    process.exitCode = 1;
});
```

Pass 64-bit IDs as decimal strings. Response IDs, table pagination totals, and SQL `affectedRows` are also decimal strings. SQL cells sent as JSON numbers use `LosslessNumber`. Use `isLosslessNumber(cell)` and `cell.toString()` to read the exact value. `CloudDmApiException` exposes `statusCode`, `errorCode`, `serverMessage`, and `requestId`.

## API reference

Look for **开放 API** in the CloudDM Documentation Center for endpoints, request and response fields, permissions, and examples. [CloudDM Documentation Center](https://www.cdmgr.com/docs/)

Pass a stable idempotency key to management writes. Each SDK can capture a subaccount creation request for replay with the same key. Use `prepareCreateSubAccount` in Java or TypeScript and `prepare_create_sub_account` in Python.

SDK maintainers can find the generation, packaging, and release steps in the [build and release guide](BUILDING.md).
