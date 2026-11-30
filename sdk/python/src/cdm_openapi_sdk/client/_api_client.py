import base64
import hashlib
import hmac
import json
import re
from datetime import datetime, timezone
from decimal import Decimal
from uuid import uuid4

from urllib3 import HTTPHeaderDict
from urllib3.exceptions import HTTPError
from urllib3.util import Timeout, parse_url

from cdm_openapi_sdk.api_client import ApiClient
from cdm_openapi_sdk.configuration import Configuration
from cdm_openapi_sdk.exceptions import ApiException
from cdm_openapi_sdk.models.execute_operation_data import ExecuteOperationData
from cdm_openapi_sdk.models.execute_operation_response import ExecuteOperationResponse
from cdm_openapi_sdk.models.sql_result import SqlResult
from cdm_openapi_sdk.models.sql_result_set import SqlResultSet
from cdm_openapi_sdk.models.sql_update_count import SqlUpdateCount
from cdm_openapi_sdk.rest import RESTResponse


_VISIBLE_ASCII = re.compile(r"[!-~]{1,128}")
_SIGNATURE_METHOD = "HmacSHA256"
_IDEMPOTENCY_KEY = "Idempotency-Key"
_SQL_RESULTS = {"RESULT_SET": SqlResultSet, "UPDATE_COUNT": SqlUpdateCount}


class CloudDmApiException(ApiException):
    """An unsuccessful HTTP response with its CloudDM error details."""

    def __init__(self, response: RESTResponse, body: str | None):
        super().__init__(http_resp=response, body=body)
        try:
            value = json.loads(body) if body else None
        except ValueError:
            value = None
        envelope = value if isinstance(value, dict) else {}
        self.request_id = _text_field(envelope, "requestId")
        self.error_code = _text_field(envelope, "code")
        self.server_message = _text_field(envelope, "msg")
        self.args = (str(self),)

    def __str__(self) -> str:
        code = f" {self.error_code}" if self.error_code is not None else ""
        request = f" (requestId {self.request_id})" if self.request_id is not None else ""
        return f"CloudDM HTTP {self.status}{code}{request}"


def _text_field(envelope: dict, field: str) -> str | None:
    value = envelope.get(field)
    return value if isinstance(value, str) else None


def validate_idempotency_key(key: str) -> None:
    if not isinstance(key, str) or _VISIBLE_ASCII.fullmatch(key) is None:
        raise ApiException(status=0, reason="Idempotency-Key must contain 1 to 128 visible ASCII characters.")


def json_body_bytes(body) -> bytes:
    if isinstance(body, bytes):
        return body
    return json.dumps(body, ensure_ascii=False, allow_nan=False).encode("utf-8")


class CloudDmApiClient(ApiClient):
    def __init__(self, base_url: str, access_key_id: str, secret_key: str):
        try:
            base = parse_url(base_url)
        except (HTTPError, TypeError):
            raise ValueError("The CloudDM base URL must be an HTTP(S) installation URL.") from None
        if (
            base.scheme not in ("http", "https")
            or not base.host
            or base.auth is not None
            or base.query is not None
            or base.fragment is not None
        ):
            raise ValueError("The CloudDM base URL must be an HTTP(S) installation URL.")
        if not isinstance(access_key_id, str) or _VISIBLE_ASCII.fullmatch(access_key_id) is None:
            raise ValueError("The access key ID must contain 1 to 128 visible ASCII characters.")
        if not isinstance(secret_key, str) or not secret_key.strip():
            raise ValueError("The secret key is required.")

        super().__init__(Configuration(host=base.url.rstrip("/")))
        self._origin = (base.scheme, base.host, base.port)
        self._context_path = (base.path or "").rstrip("/")
        self._access_key_id = access_key_id
        self._secret_key = secret_key.encode("utf-8")

    def close(self) -> None:
        self.rest_client.pool_manager.clear()

    def call_api(self, method, url, header_params=None, body=None, post_params=None, _request_timeout=None):
        target = parse_url(url)
        path = target.path or ""
        if (
            (target.scheme, target.host, target.port) != self._origin
            or not path.startswith(self._context_path + "/api/open/v1/")
            or target.auth is not None
            or target.fragment is not None
        ):
            raise ApiException(status=0, reason="Request URL is outside the CloudDM OpenAPI base URL.")
        if method != "POST" or body is None or post_params:
            raise ApiException(status=0, reason="CloudDM requests require a POST with a JSON body.")

        payload = json_body_bytes(body)
        headers = HTTPHeaderDict(header_params or {})
        key = headers.get(_IDEMPOTENCY_KEY)
        if key is not None:
            validate_idempotency_key(key)

        timestamp = datetime.now(timezone.utc).isoformat().replace("+00:00", "Z")
        nonce = str(uuid4())
        canonical = "\n".join((
            method, path[len(self._context_path):], target.query or "", self._access_key_id,
            _SIGNATURE_METHOD, timestamp, nonce, key or "", hashlib.sha256(payload).hexdigest(),
        ))
        signature = base64.b64encode(hmac.digest(self._secret_key, canonical.encode("utf-8"), "sha256"))
        headers.update({
            "Content-Type": "application/json",
            "AccessKeyId": self._access_key_id,
            "SignatureMethod": _SIGNATURE_METHOD,
            "Timestamp": timestamp,
            "SignatureNonce": nonce,
            "Signature": signature.decode("ascii"),
        })

        if isinstance(_request_timeout, tuple):
            timeout = Timeout(connect=_request_timeout[0], read=_request_timeout[1])
        else:
            timeout = Timeout(total=30 if _request_timeout is None else _request_timeout)

        # Pass the signed bytes directly to the generated client's connection pool.
        try:
            raw = self.rest_client.pool_manager.request(
                method, target.url, body=payload, headers=headers, timeout=timeout,
                preload_content=False, retries=False, redirect=False,
            )
        except HTTPError as error:
            raise ApiException(status=0, reason="Could not send the CloudDM request.") from error

        response = RESTResponse(raw)
        if 200 <= response.status < 300:
            return response
        try:
            error_body = (response.read() or b"").decode("utf-8", errors="replace")
        except HTTPError as error:
            raw.close()
            raise CloudDmApiException(response, None) from error
        raise CloudDmApiException(response, error_body)

    def deserialize(self, response_text: str, response_type: str, content_type: str | None):
        if response_type != ExecuteOperationResponse.__name__:
            return super().deserialize(response_text, response_type, content_type)

        try:
            envelope = json.loads(response_text, parse_float=Decimal)
            data = envelope["data"]
            # The generated union loader reserializes dictionaries. Construct the typed variants directly.
            results = [SqlResult(actual_instance=_SQL_RESULTS[item["type"]].from_dict(item)) for item in data["results"]]
            envelope["data"] = ExecuteOperationData(
                results=results,
                additional_properties={key: value for key, value in data.items() if key != "results"},
            )
            return ExecuteOperationResponse.from_dict(envelope)
        except (ValueError, KeyError, TypeError) as error:
            raise ApiException(status=0, reason="Could not decode the CloudDM SQL response.") from error
