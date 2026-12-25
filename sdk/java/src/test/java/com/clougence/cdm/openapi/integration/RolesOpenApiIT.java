package com.clougence.cdm.openapi.integration;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;

import com.clougence.cdm.openapi.CloudDmClient;
import com.clougence.cdm.openapi.model.*;

/**
 * Live integration tests covering all 6 Roles OpenAPI V1 endpoints:
 * listRoleAuthLabels, listRoles, getRole, createRole, updateRole, deleteRole.
 */
class RolesOpenApiIT extends OpenApiIntegrationTestSupport {

    @Test
    @Disabled(DISABLED_REASON)
    void listRoleAuthLabelsListRolesAndGetBuiltInRole() throws Exception {
        CloudDmClient client = createClient();

        // 1. listRoleAuthLabels
        var labelsResp = client.listRoleAuthLabels();
        assertEquals(ListRoleAuthLabelsResponse.CodeEnum.OK, labelsResp.getCode());
        assertNotNull(labelsResp.getData());
        assertFalse(labelsResp.getData().isEmpty(), "Expected available role auth labels");
        assertTrue(labelsResp.getData().stream().anyMatch(label -> "RDP_ROLE_READ".equals(label.getKey())));

        // 2. listRoles (unfiltered + built-in filter + custom filter)
        var allRolesResp = client.roles().listRoles(new ListRolesRequest().pageNumber(1).pageSize(50));
        assertEquals(ListRolesResponse.CodeEnum.OK, allRolesResp.getCode());
        assertNotNull(allRolesResp.getData());
        assertFalse(allRolesResp.getData().getItems().isEmpty(), "Expected at least one built-in role");

        var builtInResp = client.roles().listRoles(new ListRolesRequest().pageNumber(1).pageSize(50).innerTag(true));
        assertEquals(ListRolesResponse.CodeEnum.OK, builtInResp.getCode());
        assertFalse(builtInResp.getData().getItems().isEmpty());
        assertTrue(builtInResp.getData().getItems().stream().allMatch(role -> Boolean.TRUE.equals(role.getInnerTag())));

        var customResp = client.roles().listRoles(new ListRolesRequest().pageNumber(1).pageSize(50).innerTag(false));
        assertEquals(ListRolesResponse.CodeEnum.OK, customResp.getCode());
        assertTrue(customResp.getData().getItems().stream().allMatch(role -> Boolean.FALSE.equals(role.getInnerTag())));

        // 3. getRole on a built-in role
        RoleSummary builtIn = builtInResp.getData().getItems().get(0);
        var builtInDetail = client.roles().getRole(new RoleByIdRequest().roleId(builtIn.getRoleId()));
        assertEquals(GetRoleResponse.CodeEnum.OK, builtInDetail.getCode());
        assertEquals(builtIn.getRoleId(), builtInDetail.getData().getRoleId());
        assertEquals(Boolean.TRUE, builtInDetail.getData().getInnerTag());
        assertNotNull(builtInDetail.getData().getAuthLabelList());
        assertFalse(builtInDetail.getData().getAuthLabelList().isEmpty());
        assertNotNull(builtInDetail.getData().getRoleResPaths());
        assertTrue(builtInDetail.getData().getRoleResPaths().isEmpty());
    }

    @Test
    @Disabled(DISABLED_REASON)
    void createUpdateAndDeleteCustomRoleLifecycle() throws Exception {
        CloudDmClient client = createClient();

        // Build a valid roleResPaths fixture from existing environments/data sources when available.
        List<RoleResPath> initialScope = buildSampleRoleResPaths(client);
        String initialName = uniqueName("sdk_it_role");
        String renamedName = initialName + "_renamed";

        Long createdRoleId = null;
        try {
            // 4. createRole + idempotent replay via prepareCreateRole
            var createReq = new CreateRoleRequest()
                    .roleName(initialName)
                    .authLabelList(List.of("RDP_ROLE_READ"))
                    .roleResPaths(initialScope);
            var preparedCreate = client.prepareCreateRole(uniqueKey("role-create"), createReq);
            var firstResp = preparedCreate.execute();
            assertEquals(201, firstResp.getStatusCode());
            assertEquals(CreateRoleResponse.CodeEnum.OK, firstResp.getData().getCode());
            createdRoleId = firstResp.getData().getData().getRoleId();
            assertNotNull(createdRoleId);
            assertEquals(initialName, firstResp.getData().getData().getRoleName());
            assertEquals(Boolean.FALSE, firstResp.getData().getData().getInnerTag());

            var replayResp = preparedCreate.execute();
            assertEquals(201, replayResp.getStatusCode());
            assertEquals(createdRoleId, replayResp.getData().getData().getRoleId());

            // Verify via getRole & filtered listRoles
            var detail = client.roles().getRole(new RoleByIdRequest().roleId(createdRoleId)).getData();
            assertEquals(initialName, detail.getRoleName());
            assertEquals(Boolean.FALSE, detail.getInnerTag());
            assertTrue(detail.getAuthLabelList().contains("RDP_ROLE_READ"));
            assertEquals(initialScope.size(), detail.getRoleResPaths().size());

            var listed = client.roles().listRoles(new ListRolesRequest()
                    .pageNumber(1)
                    .pageSize(20)
                    .roleNamePrefix(initialName)
                    .innerTag(false));
            Long roleIdFinal = createdRoleId;
            assertTrue(listed.getData().getItems().stream().anyMatch(r -> roleIdFinal.equals(r.getRoleId())));

            // 5a. updateRole (partial update: rename only; omitted authLabelList & roleResPaths must be preserved)
            var renameResp = client.roles().updateRole(
                    uniqueKey("role-rename"),
                    new UpdateRoleRequest().roleId(createdRoleId).roleName(renamedName));
            assertEquals(UpdateRoleResponse.CodeEnum.OK, renameResp.getCode());
            assertEquals(createdRoleId, renameResp.getData().getRoleId());

            var afterRename = client.roles().getRole(new RoleByIdRequest().roleId(createdRoleId)).getData();
            assertEquals(renamedName, afterRename.getRoleName());
            assertTrue(afterRename.getAuthLabelList().contains("RDP_ROLE_READ"));
            assertEquals(initialScope.size(), afterRename.getRoleResPaths().size(),
                    "Omitting roleResPaths on updateRole must preserve existing scope");

            // 5b. updateRole (update authLabelList and clear roleResPaths to [] -> unrestricted)
            var clearScopeResp = client.roles().updateRole(
                    uniqueKey("role-clear-scope"),
                    new UpdateRoleRequest()
                            .roleId(createdRoleId)
                            .authLabelList(List.of("RDP_ROLE_READ", "RDP_ROLE_MANAGE"))
                            .roleResPaths(Collections.emptyList()));
            assertEquals(UpdateRoleResponse.CodeEnum.OK, clearScopeResp.getCode());
            assertEquals(createdRoleId, clearScopeResp.getData().getRoleId());

            var afterClear = client.roles().getRole(new RoleByIdRequest().roleId(createdRoleId)).getData();
            assertTrue(afterClear.getAuthLabelList().contains("RDP_ROLE_MANAGE"));
            assertTrue(afterClear.getRoleResPaths().isEmpty(),
                    "Passing empty roleResPaths must clear scope to unrestricted");

            // 6. deleteRole + idempotent replay + 404 verification
            String deleteKey = uniqueKey("role-delete");
            var deleted = client.roles().deleteRole(deleteKey, new DeleteRoleRequest().roleId(createdRoleId));
            assertEquals(DeleteRoleResponse.CodeEnum.OK, deleted.getCode());
            assertEquals(createdRoleId, deleted.getData().getRoleId());

            var deleteReplay = client.roles().deleteRole(deleteKey, new DeleteRoleRequest().roleId(createdRoleId));
            assertEquals(createdRoleId, deleteReplay.getData().getRoleId());

            Long deletedRoleId = createdRoleId;
            createdRoleId = null;
            assertApiError(404, "NOT_FOUND",
                    () -> client.roles().getRole(new RoleByIdRequest().roleId(deletedRoleId)));
        } finally {
            if (createdRoleId != null) {
                try {
                    client.roles().deleteRole(uniqueKey("role-cleanup"), new DeleteRoleRequest().roleId(createdRoleId));
                } catch (Exception ignored) {
                    // Best-effort cleanup if the test failed before deletion.
                }
            }
        }
    }

    private static List<RoleResPath> buildSampleRoleResPaths(CloudDmClient client) {
        List<RoleResPath> paths = new ArrayList<>();
        try {
            var envs = client.dataSources().listEnvironments(new PageRequest().pageNumber(1).pageSize(5)).getData().getItems();
            if (!envs.isEmpty()) {
                paths.add(new RoleResPath().envId(envs.get(0).getEnvId()));
            }
        } catch (Exception ignored) {
            // Caller may not hold datasource/environment read permissions; fall back below.
        }
        try {
            var dsList = client.dataSources().listDataSources(new ListDataSourcesRequest().pageNumber(1).pageSize(5)).getData().getItems();
            if (!dsList.isEmpty()) {
                paths.add(new RoleResPath().dsId(dsList.get(0).getDataSourceId()));
            }
        } catch (Exception ignored) {
            // Caller may not hold datasource read permissions; fall back below.
        }
        if (paths.isEmpty()) {
            paths.add(new RoleResPath().all(true));
        }
        return paths;
    }
}
