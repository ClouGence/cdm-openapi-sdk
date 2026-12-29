from collections.abc import Callable
from dataclasses import dataclass, field
from typing import Generic, TypeVar

from cdm_openapi_sdk.api.accounts_api import AccountsApi
from cdm_openapi_sdk.api.data_api import DataApi
from cdm_openapi_sdk.api.data_sources_api import DataSourcesApi
from cdm_openapi_sdk.api.metadata_api import MetadataApi
from cdm_openapi_sdk.api.roles_api import RolesApi
from cdm_openapi_sdk.api_response import ApiResponse
from cdm_openapi_sdk.models.create_role_request import CreateRoleRequest
from cdm_openapi_sdk.models.create_role_response import CreateRoleResponse
from cdm_openapi_sdk.models.create_sub_account_request import CreateSubAccountRequest
from cdm_openapi_sdk.models.create_sub_account_response import CreateSubAccountResponse
from cdm_openapi_sdk.models.list_data_source_types_response import ListDataSourceTypesResponse
from cdm_openapi_sdk.models.list_role_auth_labels_response import ListRoleAuthLabelsResponse

from ._api_client import CloudDmApiClient, CloudDmApiException, json_body_bytes, validate_idempotency_key

__all__ = ["CloudDmApiException", "CloudDmClient", "PreparedWrite"]

T = TypeVar("T")


@dataclass(frozen=True)
class PreparedWrite(Generic[T]):
    """A management write that keeps the same request body and idempotency key on replay."""

    idempotency_key: str
    _send: Callable[[], ApiResponse[T]] = field(repr=False)

    def execute(self) -> ApiResponse[T]:
        """Send the captured request with a fresh timestamp, nonce, and signature."""
        return self._send()


class CloudDmClient:
    """Client for authenticated requests to a CloudDM OpenAPI instance."""

    def __init__(self, base_url: str, access_key_id: str, secret_key: str):
        self._api_client = CloudDmApiClient(base_url, access_key_id, secret_key)
        self.data_sources = DataSourcesApi(self._api_client)
        self.metadata = MetadataApi(self._api_client)
        self.data = DataApi(self._api_client)
        self.accounts = AccountsApi(self._api_client)
        self.roles = RolesApi(self._api_client)

    def __enter__(self):
        return self

    def __exit__(self, exc_type, exc_value, traceback):
        self.close()

    def close(self) -> None:
        """Release the client's pooled connections."""
        self._api_client.close()

    def list_data_source_types(self) -> ListDataSourceTypesResponse:
        """List supported data source types using an empty JSON object."""
        return self.data_sources.list_data_source_types(body={})

    def list_role_auth_labels(self) -> ListRoleAuthLabelsResponse:
        """List available role auth labels using an empty JSON object."""
        return self.roles.list_role_auth_labels(body={})

    def prepare_create_sub_account(
        self, idempotency_key: str, request: CreateSubAccountRequest
    ) -> PreparedWrite[CreateSubAccountResponse]:
        """Capture a subaccount creation for explicit execution and replay."""
        validate_idempotency_key(idempotency_key)
        if not isinstance(request, CreateSubAccountRequest):
            raise TypeError("request must be a CreateSubAccountRequest")
        method, url, headers, body, post_params = self.accounts._create_sub_account_serialize(
            idempotency_key=idempotency_key, create_sub_account_request=request,
            _request_auth=None, _content_type=None, _headers=None, _host_index=0,
        )
        payload = json_body_bytes(body)

        def send() -> ApiResponse[CreateSubAccountResponse]:
            response = self._api_client.call_api(method, url, headers, payload, post_params)
            response.read()
            return self._api_client.response_deserialize(response, {"201": "CreateSubAccountResponse"})

        return PreparedWrite(idempotency_key, send)

    def prepare_create_role(
        self, idempotency_key: str, request: CreateRoleRequest
    ) -> PreparedWrite[CreateRoleResponse]:
        """Capture a custom role creation for explicit execution and replay."""
        validate_idempotency_key(idempotency_key)
        if not isinstance(request, CreateRoleRequest):
            raise TypeError("request must be a CreateRoleRequest")
        method, url, headers, body, post_params = self.roles._create_role_serialize(
            idempotency_key=idempotency_key, create_role_request=request,
            _request_auth=None, _content_type=None, _headers=None, _host_index=0,
        )
        payload = json_body_bytes(body)

        def send() -> ApiResponse[CreateRoleResponse]:
            response = self._api_client.call_api(method, url, headers, payload, post_params)
            response.read()
            return self._api_client.response_deserialize(response, {"201": "CreateRoleResponse"})

        return PreparedWrite(idempotency_key, send)
