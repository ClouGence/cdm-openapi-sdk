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

## Java quick start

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

For management writes, pass a stable `Idempotency-Key` to the API method. For a subaccount creation that may need replay, use `client.prepareCreateSubAccount(key, request)`. Each call to `execute()` sends the captured body with the same key and a fresh signature. The returned `ApiResponse` exposes the HTTP status and the CloudDM response envelope.

`CloudDmApiException` exposes the HTTP status, CloudDM error code, server message, and request ID for unsuccessful HTTP responses. Transport failures are reported as `ApiException`. Numeric SQL result cells returned by `client.data().executeOperation(...)` are represented as `BigDecimal`.
