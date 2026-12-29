import base64
import hashlib
import hmac
import json
import unittest
from datetime import datetime, timedelta, timezone
from decimal import Decimal
from http.server import BaseHTTPRequestHandler, HTTPServer
from threading import Thread
from urllib.parse import urlsplit

from cdm_openapi_sdk.client import CloudDmApiException, CloudDmClient
from cdm_openapi_sdk.exceptions import ApiException
from cdm_openapi_sdk.models import (
    CreateRoleRequest, CreateSubAccountRequest, ExecuteOperationRequest, ListDataSourcesRequest,
    RoleByIdRequest, RoleResPath,
)
from cdm_openapi_sdk.models.sql_result_set import SqlResultSet
from cdm_openapi_sdk.models.sql_update_count import SqlUpdateCount


CONTEXT = "/console"
ACCESS_KEY = "fixture-access-key"
SECRET_KEY = "fixture-secret-\u6d4b\u8bd5"
TYPES_PATH = "/api/open/v1/datasource/listDataSourceTypes"
SOURCES_PATH = "/api/open/v1/datasource/listDataSources"
CREATE_PATH = "/api/open/v1/account/createSubAccount"
ROLE_LABELS_PATH = "/api/open/v1/role/listRoleAuthLabels"
CREATE_ROLE_PATH = "/api/open/v1/role/createRole"
GET_ROLE_PATH = "/api/open/v1/role/getRole"
SQL_PATH = "/api/open/v1/data/executeOperation"


class CloudDmClientTest(unittest.TestCase):
    def setUp(self):
        self.sent = []
        self.writes = {}
        self.accounts_created = 0
        self.proxy_error = False

        class Handler(BaseHTTPRequestHandler):
            def do_POST(handler):
                self.handle_fixture(handler)

            def log_message(handler, *args):
                pass

        self.server = HTTPServer(("127.0.0.1", 0), Handler)
        self.thread = Thread(target=self.server.serve_forever, kwargs={"poll_interval": 0.05}, daemon=True)
        self.thread.start()
        self.base_url = f"http://127.0.0.1:{self.server.server_port}{CONTEXT}"
        self.client = CloudDmClient(self.base_url + "/", ACCESS_KEY, SECRET_KEY)

    def tearDown(self):
        self.client.close()
        self.server.shutdown()
        self.server.server_close()
        self.thread.join()

    def test_signs_empty_and_paged_requests_and_preserves_raw_query(self):
        self.assertEqual(self.client.list_data_source_types().data[0].data_source_type, "MySQL")
        self.assertEqual(self.sent[0][2], b"{}")

        page = self.client.data_sources.list_data_sources(ListDataSourcesRequest(page_number=1, page_size=20))
        self.assertEqual(page.data.items[0].data_source_id, 9223372036854775807)
        self.assertIsNone(page.data.items[0].env_id)

        reply = self.client.data_sources.api_client.call_api(
            "POST", self.base_url + TYPES_PATH + "?hint=a%2Bb%20%2f&hint=second", body={}
        )
        self.assertEqual(reply.status, 200)
        reply.read()
        self.assertEqual(urlsplit(self.sent[2][0]).query, "hint=a%2Bb%20%2F&hint=second")

        self.assertEqual(len(self.sent), 3)
        for request in self.sent:
            self.assertIsNone(request[1].get("Idempotency-Key"))
            self.verify_signature(request)

    def test_replays_same_write_with_fresh_signature_and_parses_conflict(self):
        request = CreateSubAccountRequest(
            account="fixture-user", user_name="\u6d4b\u8bd5\u7528\u6237", role_id=7,
            initial_password="fixture-password",
        )
        write = self.client.prepare_create_sub_account("fixture-key", request)
        first = write.execute()
        request.user_name = "Changed after preparing the write"
        replay = write.execute()

        self.assertEqual(write.idempotency_key, "fixture-key")
        self.assertEqual((first.status_code, replay.status_code), (201, 201))
        self.assertEqual(first.data, replay.data)
        self.assertEqual(self.accounts_created, 1)
        self.assertEqual(self.sent[0][2], self.sent[1][2])
        self.assertNotEqual(self.sent[0][1]["SignatureNonce"], self.sent[1][1]["SignatureNonce"])
        self.assertNotEqual(self.sent[0][1]["Signature"], self.sent[1][1]["Signature"])

        with self.assertRaises(CloudDmApiException) as conflict:
            self.client.accounts.create_sub_account("fixture-key", request)
        self.assertEqual(conflict.exception.status, 409)
        self.assertEqual(conflict.exception.error_code, "STATE_CONFLICT")
        self.assertEqual(conflict.exception.request_id, "request-conflict")
        self.assertEqual(conflict.exception.server_message, "Idempotency key conflicts with the request.")
        self.assertEqual(self.accounts_created, 1)

        with self.assertRaises(ApiException):
            self.client.accounts.create_sub_account(" invalid ", request)
        self.assertEqual(len(self.sent), 3)
        for attempt in self.sent:
            self.assertEqual(attempt[1]["Idempotency-Key"], "fixture-key")
            self.verify_signature(attempt)

    def test_decodes_sql_result_types_without_losing_precision(self):
        response = self.client.data.execute_operation(self.sql_request())
        result_set, update_count = [result.actual_instance for result in response.data.results]
        self.assertIsInstance(result_set, SqlResultSet)
        self.assertIsInstance(update_count, SqlUpdateCount)
        integer, fraction, empty = result_set.rows[0]
        self.assertIs(type(integer), int)
        self.assertEqual(integer, 92233720368547758081234)
        self.assertIsInstance(fraction, Decimal)
        self.assertEqual(fraction, Decimal("0.1234567890123456789"))
        self.assertIsNone(empty)
        self.assertEqual(update_count.affected_rows, 9223372036854775807)
        self.assertEqual(len(self.sent), 1)
        self.assertIsNone(self.sent[0][1].get("Idempotency-Key"))
        self.verify_signature(self.sent[0])

    def test_manages_roles_and_replays_prepared_role_creation(self):
        labels = self.client.list_role_auth_labels()
        self.assertEqual(labels.data[0].key, "RDP_DS_MANAGE")
        self.assertEqual(self.sent[0][2], b"{}")

        request = CreateRoleRequest(
            role_name="analyst",
            auth_label_list=["DM_QUERY_CONSOLE"],
            role_res_paths=[RoleResPath(env_id=3), RoleResPath(ds_id=42, path=["sales", "orders"])],
        )
        write = self.client.prepare_create_role("role-key", request)
        first = write.execute()
        request.role_name = "changed-after-prepare"
        replay = write.execute()
        self.assertEqual((first.status_code, replay.status_code), (201, 201))
        self.assertEqual(first.data.data.role_id, 10)
        self.assertEqual(self.sent[1][2], self.sent[2][2])

        detail = self.client.roles.get_role(RoleByIdRequest(role_id=10))
        self.assertEqual(detail.data.role_name, "analyst")
        self.assertEqual(detail.data.role_res_paths[0].env_id, 3)
        self.assertEqual(detail.data.role_res_paths[1].ds_id, 42)
        self.assertEqual(detail.data.role_res_paths[1].path, ["sales", "orders"])

        self.assertEqual(len(self.sent), 4)
        for sent_request in self.sent:
            self.verify_signature(sent_request)

    def test_keeps_non_json_error_and_does_not_resend_sql(self):
        self.proxy_error = True
        with self.assertRaises(CloudDmApiException) as failed:
            self.client.data.execute_operation(self.sql_request())
        error = failed.exception
        self.assertEqual(error.status, 503)
        self.assertIsNone(error.request_id)
        self.assertIsNone(error.error_code)
        self.assertEqual(error.body, "<html>proxy response</html>")
        self.assertNotIn("proxy response", str(error))
        self.assertNotIn("proxy response", repr(error))
        self.assertEqual(len(self.sent), 1)
        self.verify_signature(self.sent[0])

    @staticmethod
    def sql_request():
        return ExecuteOperationRequest(data_source_id=42, namespace_path=["sample"], sql="SELECT 1")

    def handle_fixture(self, handler):
        body = handler.rfile.read(int(handler.headers["Content-Length"]))
        self.sent.append((handler.path, handler.headers, body))
        path = urlsplit(handler.path).path.removeprefix(CONTEXT)
        if path == TYPES_PATH:
            self.reply(handler, 200, "types", [{"dataSourceType": "MySQL", "operations": ["listDataSources"],
                                               "namespaceLevels": ["SCHEMA"]}])
        elif path == SOURCES_PATH:
            self.reply(handler, 200, "sources", {"total": 1, "items": [
                {"dataSourceId": 9223372036854775807, "instanceId": "instance", "instanceDesc": "Sample",
                 "dataSourceType": "MySQL", "envId": None, "lifeCycleState": "CREATED"},
            ]})
        elif path == CREATE_PATH:
            self.create_account(handler, body)
        elif path == ROLE_LABELS_PATH:
            self.reply(handler, 200, "labels", [
                {"key": "RDP_DS_MANAGE", "category": "CAT_RDP_DS", "include": ["RDP_DS_READ"],
                 "mustSelectAndReadOnly": False},
            ])
        elif path == CREATE_ROLE_PATH:
            self.reply(handler, 201, "role-created", {"roleId": 10, "roleName": "analyst", "innerTag": False})
        elif path == GET_ROLE_PATH:
            self.reply(handler, 200, "role-detail", {
                "roleId": 10, "roleName": "analyst", "innerTag": False,
                "authLabelList": ["DM_QUERY_CONSOLE"],
                "roleResPaths": [{"envId": 3}, {"dsId": 42, "path": ["sales", "orders"]}],
            })
        elif path == SQL_PATH:
            if self.proxy_error:
                self.send_body(handler, 503, b"<html>proxy response</html>", "text/html", retry_after="0")
                return
            self.send_body(handler, 200, b'''{
                "requestId":"query","code":"OK","msg":"ok","data":{"results":[
                  {"type":"RESULT_SET","columns":[{"name":"big","type":"BIGINT"},
                    {"name":"fraction","type":"DECIMAL"},{"name":"missing","type":"VARCHAR"}],
                    "rows":[[92233720368547758081234,0.1234567890123456789,null]],"truncated":false},
                  {"type":"UPDATE_COUNT","affectedRows":9223372036854775807}]}}
                ''')
        else:
            self.reply(handler, 404, "missing", None, code="NOT_FOUND")

    def create_account(self, handler, body):
        key = handler.headers.get("Idempotency-Key")
        if key in self.writes:
            if self.writes[key] != body:
                self.reply(handler, 409, "request-conflict", None, code="STATE_CONFLICT",
                           message="Idempotency key conflicts with the request.")
                return
        else:
            self.writes[key] = body
            self.accounts_created += 1
        self.reply(handler, 201, "created", {"uid": "fixture-uid", "account": "fixture-user",
                                             "roleId": 7, "enabled": True})

    def reply(self, handler, status, request_id, data, code="OK", message="ok"):
        body = json.dumps({"requestId": request_id, "code": code, "msg": message, "data": data})
        self.send_body(handler, status, body.encode("utf-8"))

    @staticmethod
    def send_body(handler, status, body, content_type="application/json", retry_after=None):
        handler.send_response(status)
        handler.send_header("Content-Type", content_type)
        handler.send_header("Content-Length", str(len(body)))
        handler.send_header("Connection", "close")
        if retry_after is not None:
            handler.send_header("Retry-After", retry_after)
        handler.end_headers()
        handler.wfile.write(body)

    def verify_signature(self, request):
        target, headers, body = request
        url = urlsplit(target)
        self.assertTrue(url.path.startswith(CONTEXT + "/api/open/v1/"))
        self.assertEqual(headers["AccessKeyId"], ACCESS_KEY)
        self.assertEqual(headers["SignatureMethod"], "HmacSHA256")
        stamp = datetime.fromisoformat(headers["Timestamp"])
        self.assertLess(abs(datetime.now(timezone.utc) - stamp), timedelta(minutes=5))
        self.assertTrue(headers["SignatureNonce"])
        signed_text = "\n".join((
            "POST", url.path.removeprefix(CONTEXT), url.query, ACCESS_KEY, "HmacSHA256",
            headers["Timestamp"], headers["SignatureNonce"], headers.get("Idempotency-Key", ""),
            hashlib.sha256(body).hexdigest(),
        ))
        mac = hmac.new(SECRET_KEY.encode(), signed_text.encode(), hashlib.sha256)
        self.assertEqual(headers["Signature"], base64.b64encode(mac.digest()).decode("ascii"))
