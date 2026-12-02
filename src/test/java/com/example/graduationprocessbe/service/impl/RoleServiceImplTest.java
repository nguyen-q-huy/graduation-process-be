package com.example.graduationprocessbe.service.impl;

import com.example.graduationprocessbe.dto.request.CreateRoleRequest;
import com.example.graduationprocessbe.dto.response.RoleResponse;
import com.example.graduationprocessbe.entity.*;
import com.example.graduationprocessbe.exception.ApplicationException;
import com.example.graduationprocessbe.repository.*;
import com.example.graduationprocessbe.service.RbacAuditService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("RoleServiceImpl")
class RoleServiceImplTest {
    @Mock RoleRepository roles;
    @Mock RolePermissionRepository grants;
    @Mock RoleAllowedPermissionRepository allowed;
    @Mock PermissionRepository permissions;
    @Mock MenuRepository menus;
    @Mock RbacAuditService audit;
    @InjectMocks RoleServiceImpl service;

    Permission perm(String id, String code, String menu, String action, boolean enabled) {
        Permission p = new Permission();
        p.setId(id);
        p.setCode(code);
        p.setMenuCode(menu);
        p.setAction(action);
        p.setEnabled(enabled);
        return p;
    }

    Role role(String id, String code, long version) {
        Role r = new Role();
        r.setId(id);
        r.setRoleCode(code);
        r.setRoleName(code);
        r.setPermissionsVersion(version);
        return r;
    }

    RoleAllowedPermission allow(String roleId, String permId) {
        RoleAllowedPermission a = new RoleAllowedPermission();
        a.setRoleId(roleId);
        a.setPermissionId(permId);
        return a;
    }

    RolePermission grant(String roleId, String permId) {
        RolePermission g = new RolePermission();
        g.setRoleId(roleId);
        g.setPermissionId(permId);
        return g;
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    Permission view, edit, plain, disabled;
    Menu menu;

    void catalogue() {
        view = perm("p1", "m.view", "M", "VIEW", true);
        edit = perm("p2", "m.edit", "M", "EDIT", true);
        plain = perm("p3", "x", null, null, true);
        disabled = perm("p4", "off", "N", "VIEW", false);
        menu = new Menu();
        menu.setCode("M");
        menu.setPermissionCode("m.view");
        when(permissions.findAll()).thenReturn(List.of(view, edit, plain, disabled));
        when(menus.findAll()).thenReturn(List.of(menu));
    }

    @Nested
    @DisplayName("Đọc dữ liệu")
    class Read {
        @Test
        @DisplayName("getAllRoles: ADMIN có mọi quyền, vai trò khác chỉ quyền trong giới hạn")
        void getAll() {
            catalogue();
            Role admin = role("r1", "ADMIN", 1L);
            Role lect = role("r2", "LECTURER", 2L);
            when(roles.findAll()).thenReturn(List.of(lect, admin));
            when(allowed.findAll()).thenReturn(List.of(allow("r2", "p1"), allow("r2", "p4"), allow("r1", "p1")));
            when(grants.findAll()).thenReturn(List.of(grant("r2", "p1"), grant("r2", "p2"), grant("r1", "p1")));

            List<RoleResponse> out = service.getAllRoles();

            assertEquals("ADMIN", out.get(0).getRoleCode());
            assertEquals(3, out.get(0).getPermissionCount());
            assertEquals(List.of("p1"), out.get(1).getPermissionIds());
            assertEquals(List.of("m.view"), out.get(1).getPermissionCodes());
            assertEquals(List.of("p1"), out.get(1).getAllowedPermissionIds());
        }

        @Test
        @DisplayName("getRolePermissionIds: tìm thấy / không tìm thấy")
        void ids() {
            catalogue();
            when(roles.findAll()).thenReturn(List.of(role("r2", "LECTURER", 0L)));
            when(allowed.findAll()).thenReturn(List.of());
            when(grants.findAll()).thenReturn(List.of());
            assertTrue(service.getRolePermissionIds("r2").isEmpty());
            ApplicationException ex = assertThrows(ApplicationException.class, () -> service.getRolePermissionIds("zz"));
            assertEquals(HttpStatus.NOT_FOUND, ex.getStatus());
        }

        @Test
        @DisplayName("Vai trò cố định: create/update/delete đều bị từ chối")
        void fixed() {
            CreateRoleRequest req = new CreateRoleRequest();
            assertThrows(ApplicationException.class, () -> service.createRole(req));
            assertThrows(ApplicationException.class, () -> service.updateRole("r", req));
            assertThrows(ApplicationException.class, () -> service.deleteRole("r"));
        }
    }

    @Nested
    @DisplayName("updateRolePermissions")
    class Update {
        Role lecturer;

        void setup() {
            catalogue();
            lecturer = role("r2", "LECTURER", 5L);
            when(roles.lockById("r2")).thenReturn(Optional.of(lecturer));
            when(allowed.findByRoleId("r2")).thenReturn(List.of(allow("r2", "p1"), allow("r2", "p2"), allow("r2", "p3")));
            when(grants.findByRoleId("r2")).thenReturn(List.of(grant("r2", "p3")));
        }

        @Test
        @DisplayName("Không tìm thấy vai trò")
        void notFound() {
            when(roles.lockById("zz")).thenReturn(Optional.empty());
            assertThrows(ApplicationException.class, () -> service.updateRolePermissions("zz", List.of(), 0));
        }

        @Test
        @DisplayName("ADMIN không được sửa")
        void admin() {
            when(roles.lockById("r1")).thenReturn(Optional.of(role("r1", "ADMIN", 0L)));
            assertThrows(ApplicationException.class, () -> service.updateRolePermissions("r1", List.of(), 0));
        }

        @Test
        @DisplayName("Sai phiên bản thì xung đột")
        void stale() {
            setup();
            ApplicationException ex = assertThrows(ApplicationException.class,
                () -> service.updateRolePermissions("r2", List.of("p1"), 4));
            assertEquals(HttpStatus.CONFLICT, ex.getStatus());
        }

        @Test
        @DisplayName("Danh sách null thì IllegalArgumentException")
        void nullList() {
            setup();
            assertThrows(IllegalArgumentException.class, () -> service.updateRolePermissions("r2", null, 5));
        }

        @Test
        @DisplayName("Quyền yêu cầu không hợp lệ")
        void invalid() {
            setup();
            assertThrows(IllegalArgumentException.class,
                () -> service.updateRolePermissions("r2", List.of("p1", "nope"), 5));
        }

        @Test
        @DisplayName("Ngoài phạm vi vai trò (giới hạn thay đổi giữa hai lần đọc)")
        void scope() {
            setup();
            when(allowed.findByRoleId("r2")).thenReturn(List.of(allow("r2", "p1"), allow("r2", "p2")))
                .thenReturn(List.of());
            ApplicationException ex = assertThrows(ApplicationException.class,
                () -> service.updateRolePermissions("r2", List.of("p1"), 5));
            assertEquals("ROLE_SCOPE", ex.getErrorCode());
        }

        @Test
        @DisplayName("Không có xác thực: lưu thành công, tăng version, ghi audit")
        void okNoAuth() {
            setup();
            service.updateRolePermissions("r2", List.of("p1", "p3"), 5);
            verify(grants).deleteByRoleId("r2");
            verify(grants).flush();
            verify(grants).saveAll(any());
            verify(roles).save(lecturer);
            assertEquals(6L, lecturer.getPermissionsVersion());
            verify(audit).record(eq("ROLE_PERMISSIONS_UPDATED"), eq("r2"), any(), any());
        }

        @Test
        @DisplayName("Người dùng ADMIN được lưu mà không kiểm tra phạm vi")
        void okAdminAuth() {
            setup();
            SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken("a", "b",
                List.of(new SimpleGrantedAuthority("ROLE_ADMIN"))));
            service.updateRolePermissions("r2", List.of("p1"), 5);
            verify(permissions, never()).findAllById(any());
        }

        @Test
        @DisplayName("Người không phải ADMIN cấp quyền ngoài phạm vi bị cấm")
        void forbidden() {
            setup();
            SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken("a", "b",
                List.of(new SimpleGrantedAuthority("ROLE_FACULTY_STAFF"), new SimpleGrantedAuthority("m.view"))));
            when(permissions.findAllById(any())).thenReturn(List.of(view, edit));
            ApplicationException ex = assertThrows(ApplicationException.class,
                () -> service.updateRolePermissions("r2", List.of("p1"), 5));
            assertEquals(HttpStatus.FORBIDDEN, ex.getStatus());
        }

        @Test
        @DisplayName("Người không phải ADMIN cấp quyền trong phạm vi được phép")
        void nonAdminOk() {
            setup();
            SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken("a", "b",
                List.of(new SimpleGrantedAuthority("ROLE_FACULTY_STAFF"), new SimpleGrantedAuthority("m.view"),
                    new SimpleGrantedAuthority("m.edit"), new SimpleGrantedAuthority("x"))));
            when(permissions.findAllById(any())).thenReturn(List.of(view, edit));
            service.updateRolePermissions("r2", List.of("p1"), 5);
            verify(roles).save(lecturer);
        }
    }
}
