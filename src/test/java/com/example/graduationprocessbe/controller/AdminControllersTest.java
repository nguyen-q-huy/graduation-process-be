package com.example.graduationprocessbe.controller;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.example.graduationprocessbe.dto.ApiResponseWrapper;
import com.example.graduationprocessbe.dto.request.*;
import com.example.graduationprocessbe.dto.response.*;
import com.example.graduationprocessbe.entity.User;
import com.example.graduationprocessbe.repository.UserRepository;
import com.example.graduationprocessbe.security.CustomUserDetails;
import com.example.graduationprocessbe.service.*;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("Controller quản trị: Auth, Role, Permission, Menu, User, Rbac, Department, Audit")
class AdminControllersTest {

    @Mock AuthService authService;
    @Mock RoleService roleService;
    @Mock PermissionService permissionService;
    @Mock MenuService menuService;
    @Mock UserRepository userRepository;
    @Mock UserService userService;
    @Mock RbacSetupService rbacSetupService;
    @Mock UserImportService userImportService;
    @Mock DepartmentService departmentService;
    @Mock AuditLogService auditLogService;
    @Mock UserPermissionService userPermissionService;

    private MenuResponse menu(String label, String code, List<MenuResponse> children) {
        MenuResponse m = mock(MenuResponse.class);
        when(m.getLabel()).thenReturn(label);
        when(m.getCode()).thenReturn(code);
        when(m.getChildren()).thenReturn(children);
        return m;
    }

    @Nested
    @DisplayName("AuthController")
    class Auth {
        AuthController c;

        @BeforeEach
        void init() {
            c = new AuthController(authService);
        }

        @Test
        @DisplayName("Logout cắt tiền tố Bearer và thu hồi token")
        void logout() {
            ApiResponseWrapper<Void> r = c.logout("Bearer tok123");
            verify(authService).logout("tok123");
            assertEquals("SUCCESS", r.getStatus());
        }

        @Test
        @DisplayName("me() gắn role/permission từ principal")
        void me() {
            CustomUserDetails p = new CustomUserDetails("u1", "a", "p", "A", "e", "ADMIN", "ACTIVE",
                    List.of("ADMIN"), Set.of("X"), List.of());
            UserResponse resp = mock(UserResponse.class);
            when(authService.getCurrentUser("u1")).thenReturn(resp);
            var auth = new UsernamePasswordAuthenticationToken(p, null, p.getAuthorities());
            ApiResponseWrapper<UserResponse> r = c.me(auth);
            verify(resp).setRoles(List.of("ADMIN"));
            verify(resp).setPermissions(Set.of("X"));
            assertSame(resp, r.getData());
        }

        @Test
        @DisplayName("Login 200 và register 201")
        void loginRegister() {
            LoginResponse lr = mock(LoginResponse.class);
            when(authService.login(any())).thenReturn(lr);
            ResponseEntity<ApiResponseWrapper<LoginResponse>> l = c.login(mock(LoginRequest.class));
            assertEquals(HttpStatus.OK, l.getStatusCode());
            assertSame(lr, l.getBody().getData());
            ResponseEntity<ApiResponseWrapper<UserResponse>> r = c.register(mock(CreateUserRequest.class));
            assertEquals(HttpStatus.CREATED, r.getStatusCode());
        }
    }

    @Nested
    @DisplayName("MenuController")
    class Menus {
        MenuController c;

        @BeforeEach
        void init() {
            c = new MenuController(menuService, userRepository);
        }

        @Test
        @DisplayName("my-menus với CustomUserDetails")
        void myMenusPrincipal() {
            CustomUserDetails p = new CustomUserDetails("u1", "a", "p", "A", "e", "ADMIN", "ACTIVE", List.of(), Set.of(), List.of());
            var auth = new UsernamePasswordAuthenticationToken(p, null, List.of());
            when(menuService.getUserMenus("u1", "r")).thenReturn(List.of());
            assertEquals(HttpStatus.OK, c.getMyMenus(auth, "r").getStatusCode());
            verify(menuService).getUserMenus("u1", "r");
        }

        @Test
        @DisplayName("my-menus với principal khác tra theo username; không có thì lỗi")
        void myMenusUsername() {
            User u = new User();
            u.setId("u9");
            when(userRepository.findByUsername("bob")).thenReturn(Optional.of(u));
            when(userRepository.findByUsername("none")).thenReturn(Optional.empty());
            c.getMyMenus(new TestingAuthenticationToken("bob", "x"), null);
            verify(menuService).getUserMenus("u9", null);
            assertThrows(RuntimeException.class, () -> c.getMyMenus(new TestingAuthenticationToken("none", "x"), null));
        }

        @Test
        @DisplayName("master tree, master-page lọc/phân trang và CRUD")
        void master() {
            MenuResponse child = menu("Con", "child-code", null);
            MenuResponse root = menu("Gốc", "root", List.of(child));
            MenuResponse leaf = menu("Lá", "leaf", List.of());
            when(menuService.getMasterMenuTree()).thenReturn(List.of(root, leaf));

            assertEquals(2, c.getMasterMenus().getBody().getData().size());
            @SuppressWarnings("unchecked")
            List<MenuResponse> all = (List<MenuResponse>) c.getMasterMenusPage(null, null, null).getBody().getData();
            assertEquals(3, all.size());
            @SuppressWarnings("unchecked")
            List<MenuResponse> found = (List<MenuResponse>) c.getMasterMenusPage(null, null, " CHILD ").getBody().getData();
            assertEquals(1, found.size());
            Object paged = c.getMasterMenusPage(1, 2, null).getBody().getData();
            assertInstanceOf(PageResponse.class, paged);

            assertEquals(HttpStatus.OK, c.createMenu(mock(CreateMenuRequest.class)).getStatusCode());
            assertEquals(HttpStatus.OK, c.updateMenu("1", mock(UpdateMenuRequest.class)).getStatusCode());
            c.deleteMenu("1");
            verify(menuService).deleteMenu("1");
        }
    }

    @Nested
    @DisplayName("Role / Permission / UserPermission / Rbac")
    class Rbac {
        @Test
        @DisplayName("RoleController lọc theo từ khóa, phân trang, CRUD")
        void roles() {
            RoleResponse a = mock(RoleResponse.class);
            when(a.getRoleCode()).thenReturn("ADMIN");
            when(a.getRoleName()).thenReturn("Quản trị");
            RoleResponse b = mock(RoleResponse.class);
            when(b.getRoleCode()).thenReturn("STUDENT");
            when(b.getRoleName()).thenReturn("Sinh viên");
            when(roleService.getAllRoles()).thenReturn(List.of(a, b));
            RoleController c = new RoleController(roleService);

            assertEquals(2, ((List<?>) c.getAllRoles(null, null, null).getBody().getData()).size());
            assertEquals(1, ((List<?>) c.getAllRoles(null, null, "admin").getBody().getData()).size());
            assertEquals(1, ((List<?>) c.getAllRoles(null, null, "sinh").getBody().getData()).size());
            assertInstanceOf(PageResponse.class, c.getAllRoles(1, 1, "").getBody().getData());

            assertEquals(HttpStatus.OK, c.createRole(mock(CreateRoleRequest.class)).getStatusCode());
            c.updateRole("r1", mock(CreateRoleRequest.class));
            c.deleteRole("r1");
            verify(roleService).deleteRole("r1");
            assertEquals(HttpStatus.OK, c.getRolePermissionIds("r1").getStatusCode());
            AssignPermissionsRequest req = mock(AssignPermissionsRequest.class);
            when(req.getPermissionIds()).thenReturn(List.of("p"));
            when(req.getExpectedVersion()).thenReturn(3L);
            c.updateRolePermissions("r1", req);
            verify(roleService).updateRolePermissions("r1", List.of("p"), 3L);
        }

        @Test
        @DisplayName("PermissionController lọc theo từ khóa và module")
        void permissions() {
            PermissionResponse p1 = mock(PermissionResponse.class);
            when(p1.getCode()).thenReturn("USER_READ");
            when(p1.getName()).thenReturn("Xem user");
            when(p1.getModule()).thenReturn("USER");
            PermissionResponse p2 = mock(PermissionResponse.class);
            when(p2.getCode()).thenReturn("ROLE_READ");
            when(p2.getName()).thenReturn("Xem role");
            when(p2.getModule()).thenReturn("ROLE");
            when(permissionService.getAllPermissions()).thenReturn(List.of(p1, p2));
            PermissionController c = new PermissionController(permissionService);

            assertEquals(2, ((List<?>) c.getAllPermissions(null, null, null, null).getBody().getData()).size());
            assertEquals(1, ((List<?>) c.getAllPermissions(null, null, "user_", "all").getBody().getData()).size());
            assertEquals(1, ((List<?>) c.getAllPermissions(null, null, null, "role").getBody().getData()).size());
            assertEquals(1, ((List<?>) c.getAllPermissions(null, null, "xem role", null).getBody().getData()).size());
            assertInstanceOf(PageResponse.class, c.getAllPermissions(1, 5, null, null).getBody().getData());
        }

        @Test
        @DisplayName("RbacSetupController và UserPermissionController ủy quyền cho service")
        void rbac() {
            RbacSetupController c = new RbacSetupController(rbacSetupService);
            var auth = new TestingAuthenticationToken("a", "b");
            c.setup(auth);
            verify(rbacSetupService).snapshot(auth);
            c.addMember(new RbacSetupController.Member("u", "r", "round"));
            verify(rbacSetupService).addMember("u", "r", "round");
            c.removeMember("m1");
            verify(rbacSetupService).removeMember("m1");
            UpdateMenuRequest menu = mock(UpdateMenuRequest.class);
            c.configure("m", new RbacSetupController.MenuConfiguration(menu));
            verify(rbacSetupService).configureMenu("m", menu);

            UserPermissionController up = new UserPermissionController(userPermissionService);
            up.get("u", "round");
            verify(userPermissionService).snapshot("u", "round");
            up.update("u", new UserPermissionController.UpdateRequest(List.of("p"), "round", 2L));
            verify(userPermissionService).update("u", "round", List.of("p"), 2L);
        }
    }

    @Nested
    @DisplayName("UserController")
    class Users {
        UserController c;

        @BeforeEach
        void init() {
            c = new UserController(userService, rbacSetupService, userImportService);
        }

        private UserResponse user(String name, String email, String username, String type) {
            UserResponse u = mock(UserResponse.class);
            when(u.getFullName()).thenReturn(name);
            when(u.getEmail()).thenReturn(email);
            when(u.getUsername()).thenReturn(username);
            when(u.getUserType()).thenReturn(type);
            return u;
        }

        @Test
        @DisplayName("Danh sách người dùng: lọc từ khóa, loại, phân trang")
        void list() {
            var u1 = user("Nguyễn A", "a@x.com", "sv1", "STUDENT");
            var u2 = user("Trần B", "b@x.com", "gv1", "LECTURER");
            when(userService.getAllUsers()).thenReturn(List.of(u1, u2));
            assertEquals(2, ((List<?>) c.getAllUsers(null, null, null, null).getBody().getData()).size());
            assertEquals(1, ((List<?>) c.getAllUsers(null, null, "b@x", null).getBody().getData()).size());
            assertEquals(1, ((List<?>) c.getAllUsers(null, null, "gv1", "lecturer").getBody().getData()).size());
            assertEquals(1, ((List<?>) c.getAllUsers(null, null, "nguyễn", "all").getBody().getData()).size());
            assertInstanceOf(PageResponse.class, c.getAllUsers(1, 1, null, null).getBody().getData());
        }

        @Test
        @DisplayName("Tạo/sửa user, gán/gỡ role, import")
        void crud() {
            assertEquals(HttpStatus.OK, c.createUser(mock(CreateUserRequest.class)).getStatusCode());
            c.updateUser("u", mock(UpdateUserRequest.class));
            verify(userService).updateUser(eq("u"), any());
            AssignRoleRequest ar = mock(AssignRoleRequest.class);
            when(ar.getRoleId()).thenReturn("r");
            when(ar.getThesisRoundId()).thenReturn("round");
            c.assignRoleToUser("u", ar);
            verify(rbacSetupService).addMember("u", "r", "round");
            c.removeRoleFromUser("u", "r");
            verify(rbacSetupService).removeMembers("u", "r");

            when(userImportService.template()).thenReturn(new byte[] {1});
            ResponseEntity<byte[]> t = c.importTemplate();
            assertArrayEquals(new byte[] {1}, t.getBody());
            assertTrue(t.getHeaders().getContentDisposition().getFilename().endsWith(".xlsx"));
            MockMultipartFile f = new MockMultipartFile("file", "u.xlsx", "application/octet-stream", new byte[] {1});
            c.importUsers(f, false);
            verify(userImportService).importUsers(f, false);
        }
    }

    @Nested
    @DisplayName("Department / AuditLog")
    class DeptAudit {
        @Test
        @DisplayName("DepartmentController ủy quyền cho service")
        void dept() {
            DepartmentController c = new DepartmentController(departmentService);
            assertEquals(HttpStatus.OK, c.create(mock(CreateDepartmentRequest.class)).getStatusCode());
            c.search("k", 1, 10, "deptCode", "asc");
            verify(departmentService).search("k", 1, 10, "deptCode", "asc");
            c.getById("d");
            c.update("d", mock(UpdateDepartmentRequest.class));
            c.delete("d");
            verify(departmentService).delete("d");
        }

        @Test
        @DisplayName("AuditLogController tạo, tìm kiếm, xem chi tiết")
        void audit() {
            AuditLogController c = new AuditLogController(auditLogService);
            c.create(mock(CreateAuditLogRequest.class));
            c.search("p", "a", "n", null, null, 1, 10, null, "desc");
            verify(auditLogService).search("p", "a", "n", null, null, 1, 10, null, "desc");
            c.getById("1");
            verify(auditLogService).getById("1");
            assertNotNull(new SimpleGrantedAuthority("x"));
            GrantedAuthority g = new SimpleGrantedAuthority("y");
            assertEquals("y", g.getAuthority());
        }
    }
}
