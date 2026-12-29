package com.clougence.cdm.openapi.integration;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Collections;
import java.util.List;

import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;

import com.clougence.cdm.openapi.CloudDmClient;
import com.clougence.cdm.openapi.model.*;

/**
 * Live integration tests covering all 7 Accounts OpenAPI V1 endpoints:
 * listSubAccounts, getSubAccount, listAssignableRoles, createSubAccount,
 * updateSubAccount, setSubAccountRole, setSubAccountEnabled.
 *
 * <p>Note: OpenAPI V1 intentionally does not expose deleteSubAccount, so the write lifecycle test
 * disables the temporary subaccount in {@code finally}.
 */
class AccountsOpenApiIT extends OpenApiIntegrationTestSupport {

    @Test
    @Disabled(DISABLED_REASON)
    void listSubAccountsGetSubAccountAndListAssignableRoles() throws Exception {
        CloudDmClient client = createClient();

        // 1. listSubAccounts
        var pageResp = client.accounts().listSubAccounts(new ListSubAccountsRequest().pageNumber(1).pageSize(50));
        assertEquals(ListSubAccountsResponse.CodeEnum.OK, pageResp.getCode());
        assertNotNull(pageResp.getData());
        assertNotNull(pageResp.getData().getItems());

        // 2. getSubAccount (on first visible subaccount if present)
        if (!pageResp.getData().getItems().isEmpty()) {
            SubAccountSummary first = pageResp.getData().getItems().get(0);
            var detailResp = client.accounts().getSubAccount(new SubAccountByUidRequest().uid(first.getUid()));
            assertEquals(GetSubAccountResponse.CodeEnum.OK, detailResp.getCode());
            assertEquals(first.getUid(), detailResp.getData().getUid());
            assertEquals(first.getAccount(), detailResp.getData().getAccount());
            assertEquals(first.getRoleId(), detailResp.getData().getRoleId());

            // Filtered listSubAccounts
            var filtered = client.accounts().listSubAccounts(new ListSubAccountsRequest()
                    .pageNumber(1)
                    .pageSize(20)
                    .userNameOrSubAccountPrefix(first.getAccount())
                    .roleId(first.getRoleId())
                    .enabled(first.getEnabled()));
            assertEquals(ListSubAccountsResponse.CodeEnum.OK, filtered.getCode());
            assertTrue(filtered.getData().getItems().stream().anyMatch(item -> first.getUid().equals(item.getUid())));
        }

        // 3. listAssignableRoles
        var rolesResp = client.accounts().listAssignableRoles(Collections.emptyMap());
        assertEquals(ListAssignableRolesResponse.CodeEnum.OK, rolesResp.getCode());
        assertNotNull(rolesResp.getData());
        assertFalse(rolesResp.getData().isEmpty(), "Expected at least one assignable role");
    }

    @Test
    @Disabled(DISABLED_REASON)
    void createUpdateRoleAndEnabledLifecycle() throws Exception {
        CloudDmClient client = createClient();

        List<AssignableRole> assignableRoles = client.accounts()
                .listAssignableRoles(Collections.emptyMap())
                .getData();
        assertFalse(assignableRoles.isEmpty(), "Expected at least one assignable role");
        Long initialRoleId = assignableRoles.get(0).getRoleId();
        Long alternateRoleId = assignableRoles.size() > 1 ? assignableRoles.get(1).getRoleId() : null;
        Long tempRoleId = null;

        String accountName = uniqueName("sdk_it_acct");
        String createdUid = null;
        try {
            if (alternateRoleId == null) {
                var createdRole = client.roles().createRole(
                        uniqueKey("acct-it-role"),
                        new CreateRoleRequest()
                                .roleName(uniqueName("sdk_it_acct_role"))
                                .authLabelList(List.of("RDP_USER_READ")));
                tempRoleId = createdRole.getData().getRoleId();
                alternateRoleId = tempRoleId;
            }

            // 4. createSubAccount + idempotent replay via prepareCreateSubAccount
            var createReq = new CreateSubAccountRequest()
                    .account(accountName)
                    .userName("SDK IT Initial User")
                    .roleId(initialRoleId)
                    .initialPassword("SdkIt#Pass2026!");
            var prepared = client.prepareCreateSubAccount(uniqueKey("acct-create"), createReq);
            var firstResp = prepared.execute();
            assertEquals(201, firstResp.getStatusCode());
            assertEquals(CreateSubAccountResponse.CodeEnum.OK, firstResp.getData().getCode());
            createdUid = firstResp.getData().getData().getUid();
            assertNotNull(createdUid);
            assertEquals(accountName, firstResp.getData().getData().getAccount());
            assertEquals(initialRoleId, firstResp.getData().getData().getRoleId());
            assertEquals(Boolean.TRUE, firstResp.getData().getData().getEnabled());

            var replayResp = prepared.execute();
            assertEquals(201, replayResp.getStatusCode());
            assertEquals(createdUid, replayResp.getData().getData().getUid());

            // Verify via getSubAccount and listSubAccounts
            var detail = client.accounts().getSubAccount(new SubAccountByUidRequest().uid(createdUid)).getData();
            assertEquals(accountName, detail.getAccount());
            assertEquals("SDK IT Initial User", detail.getUserName());

            // 5. updateSubAccount (set fields, then clear optional email/phone)
            var updated = client.accounts().updateSubAccount(
                    uniqueKey("acct-update"),
                    new UpdateSubAccountRequest()
                            .uid(createdUid)
                            .userName("SDK IT Updated User")
                            .email("sdk-it@example.com")
                            .phone("13800138000"));
            assertEquals(UpdateSubAccountResponse.CodeEnum.OK, updated.getCode());
            assertEquals(createdUid, updated.getData().getUid());

            var afterUpdate = client.accounts().getSubAccount(new SubAccountByUidRequest().uid(createdUid)).getData();
            assertEquals("SDK IT Updated User", afterUpdate.getUserName());
            assertEquals("sdk-it@example.com", afterUpdate.getEmail());
            assertEquals("13800138000", afterUpdate.getPhone());

            client.accounts().updateSubAccount(
                    uniqueKey("acct-clear"),
                    new UpdateSubAccountRequest().uid(createdUid).email("").phone(""));
            var afterClear = client.accounts().getSubAccount(new SubAccountByUidRequest().uid(createdUid)).getData();
            assertNull(afterClear.getEmail());
            assertNull(afterClear.getPhone());

            // 6. setSubAccountRole (switch to alternateRoleId, then back to initialRoleId)
            var roleChanged = client.accounts().setSubAccountRole(
                    uniqueKey("acct-role-alt"),
                    new SetSubAccountRoleRequest().uid(createdUid).roleId(alternateRoleId));
            assertEquals(SetSubAccountRoleResponse.CodeEnum.OK, roleChanged.getCode());
            assertEquals(alternateRoleId, roleChanged.getData().getRoleId());
            assertEquals(alternateRoleId,
                    client.accounts().getSubAccount(new SubAccountByUidRequest().uid(createdUid)).getData().getRoleId());

            var roleRestored = client.accounts().setSubAccountRole(
                    uniqueKey("acct-role-restore"),
                    new SetSubAccountRoleRequest().uid(createdUid).roleId(initialRoleId));
            assertEquals(initialRoleId, roleRestored.getData().getRoleId());

            // 7. setSubAccountEnabled (disable -> enable)
            var disabled = client.accounts().setSubAccountEnabled(
                    uniqueKey("acct-disable"),
                    new SetSubAccountEnabledRequest().uid(createdUid).enabled(false));
            assertEquals(SetSubAccountEnabledResponse.CodeEnum.OK, disabled.getCode());
            assertEquals(Boolean.FALSE, disabled.getData().getEnabled());
            assertEquals(Boolean.FALSE,
                    client.accounts().getSubAccount(new SubAccountByUidRequest().uid(createdUid)).getData().getEnabled());

            var reenabled = client.accounts().setSubAccountEnabled(
                    uniqueKey("acct-enable"),
                    new SetSubAccountEnabledRequest().uid(createdUid).enabled(true));
            assertEquals(Boolean.TRUE, reenabled.getData().getEnabled());
            assertEquals(Boolean.TRUE,
                    client.accounts().getSubAccount(new SubAccountByUidRequest().uid(createdUid)).getData().getEnabled());
        } finally {
            if (createdUid != null) {
                try {
                    client.accounts().setSubAccountEnabled(
                            uniqueKey("acct-cleanup-disable"),
                            new SetSubAccountEnabledRequest().uid(createdUid).enabled(false));
                } catch (Exception ignored) {
                    // Best-effort cleanup.
                }
            }
            if (tempRoleId != null) {
                try {
                    client.roles().deleteRole(uniqueKey("acct-it-role-cleanup"), new DeleteRoleRequest().roleId(tempRoleId));
                } catch (Exception ignored) {
                    // Best-effort cleanup.
                }
            }
        }
    }
}
