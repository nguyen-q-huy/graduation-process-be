package com.example.graduationprocessbe.service.impl;

import com.example.graduationprocessbe.dto.request.CreateMenuRequest;
import com.example.graduationprocessbe.dto.request.UpdateMenuRequest;
import com.example.graduationprocessbe.dto.response.MenuResponse;
import com.example.graduationprocessbe.entity.Menu;
import com.example.graduationprocessbe.entity.Permission;
import com.example.graduationprocessbe.entity.Role;
import com.example.graduationprocessbe.entity.RoleAllowedPermission;
import com.example.graduationprocessbe.entity.RolePermission;
import com.example.graduationprocessbe.entity.User;
import com.example.graduationprocessbe.exception.ApplicationException;
import com.example.graduationprocessbe.mapper.MenuMapper;
import com.example.graduationprocessbe.mapper.MenuMapperImpl;
import com.example.graduationprocessbe.repository.*;
import com.example.graduationprocessbe.service.EffectivePermissionService;
import com.example.graduationprocessbe.service.RbacAuditService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("MenuServiceImpl")
class MenuServiceImplTest {
    @Mock MenuRepository menuRepository;
    @Mock UserRoleRepository userRoleRepository;
    @Spy MenuMapper menuMapper = new MenuMapperImpl();
    @Mock PermissionRepository permissionRepository;
    @Mock RolePermissionRepository rolePermissionRepository;
    @Mock EffectivePermissionService effectivePermissions;
    @Mock RbacAuditService audit;
    @Mock RoleAllowedPermissionRepository allowed;
    @Mock RoleRepository roles;
    @Mock JdbcTemplate jdbc;
    @Mock UserRepository users;
    @InjectMocks MenuServiceImpl service;

    Menu menu(String id, String code, String parent, String perm, String path) {
        Menu m = new Menu();
        m.setId(id);
        m.setCode(code);
        m.setLabel("L-" + code);
        m.setParentId(parent);
        m.setPermissionCode(perm);
        m.setPath(path);
        m.setActive(true);
        return m;
    }

    void accessSupport() {
        Role admin = new Role();
        admin.setId("ra");
        when(roles.findByRoleCode("ADMIN")).thenReturn(Optional.of(admin));
        when(menuRepository.save(any(Menu.class))).thenAnswer(i -> i.getArgument(0));
    }

    @Nested
    @DisplayName("createMenu")
    class Create {
        CreateMenuRequest req(String code, String parent, String path) {
            CreateMenuRequest r = new CreateMenuRequest();
            r.setCode(code);
            r.setLabel("Nhãn");
            r.setParentId(parent);
            r.setPath(path);
            return r;
        }

        @Test
        @DisplayName("Trùng mã")
        void dup() {
            when(menuRepository.existsByCode("a")).thenReturn(true);
            assertThrows(ApplicationException.class, () -> service.createMenu(req("a", null, null)));
        }

        @Test
        @DisplayName("Tạo thành công: sinh quyền VIEW_ và cấp cho ADMIN")
        void ok() {
            accessSupport();
            MenuResponse r = service.createMenu(req("my-menu", null, "/x"));
            assertEquals("VIEW_MY_MENU", r.getPermissionCode());
            verify(permissionRepository).save(argThat(p -> "VIEW_MY_MENU".equals(p.getCode()) && "VIEW".equals(p.getAction())));
            verify(allowed).save(any(RoleAllowedPermission.class));
            verify(audit).record(eq("MENU_CREATED"), any(), any(), eq("my-menu"));
        }

        @Test
        @DisplayName("Quyền đã tồn tại và ADMIN đã được cấp thì không tạo thêm")
        void existingPermission() {
            accessSupport();
            Permission p = new Permission();
            p.setId("p1");
            p.setMenuCode("my-menu");
            when(permissionRepository.findByCode("VIEW_MY_MENU")).thenReturn(Optional.of(p));
            when(allowed.existsByRoleIdAndPermissionId("ra", "p1")).thenReturn(true);
            service.createMenu(req("my-menu", null, null));
            verify(allowed, never()).save(any());
        }

        @Test
        @DisplayName("Mã quyền trùng menu khác / mã quá dài / path sai")
        void errors() {
            accessSupport();
            Permission p = new Permission();
            p.setMenuCode("other");
            when(permissionRepository.findByCode("VIEW_MY_MENU")).thenReturn(Optional.of(p));
            assertThrows(ApplicationException.class, () -> service.createMenu(req("my-menu", null, null)));
            assertThrows(ApplicationException.class, () -> service.createMenu(req("x".repeat(100), null, null)));
            assertThrows(ApplicationException.class, () -> service.createMenu(req("m", null, "bad")));
        }

        @Test
        @DisplayName("Menu cha không tồn tại / là màn hình quản trị / phân cấp chu trình")
        void hierarchy() {
            accessSupport();
            when(menuRepository.findById("none")).thenReturn(Optional.empty());
            assertThrows(ApplicationException.class, () -> service.createMenu(req("m", "none", null)));
            when(menuRepository.findById("pu")).thenReturn(Optional.of(menu("pu", "users", null, null, null)));
            assertThrows(ApplicationException.class, () -> service.createMenu(req("m", "pu", null)));
            when(menuRepository.findById("a")).thenReturn(Optional.of(menu("a", "ca", "b", null, null)));
            when(menuRepository.findById("b")).thenReturn(Optional.of(menu("b", "cb", "a", null, null)));
            assertThrows(ApplicationException.class, () -> service.createMenu(req("m", "a", null)));
        }
    }

    @Nested
    @DisplayName("updateMenu")
    class Update {
        UpdateMenuRequest req(String parent, String path, Boolean active) {
            UpdateMenuRequest r = new UpdateMenuRequest();
            r.setLabel("Mới");
            r.setParentId(parent);
            r.setPath(path);
            r.setActive(active);
            return r;
        }

        @Test
        @DisplayName("Không tìm thấy")
        void notFound() {
            when(menuRepository.findById("x")).thenReturn(Optional.empty());
            assertThrows(ApplicationException.class, () -> service.updateMenu("x", req(null, null, true)));
        }

        @Test
        @DisplayName("Menu lá được cập nhật và tính lại quyền")
        void leaf() {
            accessSupport();
            Menu m = menu("m1", "abc", null, "VIEW_ABC", "/abc");
            when(menuRepository.findById("m1")).thenReturn(Optional.of(m));
            when(menuRepository.findAll()).thenReturn(List.of(m));
            MenuResponse r = service.updateMenu("m1", req(null, "/abc", true));
            assertEquals("Mới", r.getLabel());
            verify(permissionRepository).save(any(Permission.class));
            verify(audit).record(eq("MENU_UPDATED"), eq("m1"), any(), eq("Mới"));
        }

        @Test
        @DisplayName("Menu có con thì không tính lại quyền")
        void withChildren() {
            accessSupport();
            Menu m = menu("m1", "abc", null, "VIEW_ABC", "/abc");
            Menu child = menu("m2", "kid", "m1", null, null);
            when(menuRepository.findById("m1")).thenReturn(Optional.of(m));
            when(menuRepository.findAll()).thenReturn(List.of(m, child));
            service.updateMenu("m1", req(null, "/abc", true));
            verify(permissionRepository, never()).save(any());
        }

        @Test
        @DisplayName("Menu quản trị cốt lõi không được ẩn / đổi đường dẫn / đổi nhóm")
        void core() {
            Menu m = menu("m1", "users", null, "VIEW_USERS", "/users");
            when(menuRepository.findById("m1")).thenReturn(Optional.of(m));
            assertThrows(ApplicationException.class, () -> service.updateMenu("m1", req(null, "/users", false)));
            assertThrows(ApplicationException.class, () -> service.updateMenu("m1", req(null, "/other", true)));
            assertThrows(ApplicationException.class, () -> service.updateMenu("m1", req("p", "/users", true)));
        }
    }

    @Nested
    @DisplayName("deleteMenu")
    class Delete {
        @Test
        @DisplayName("Không tồn tại")
        void notFound() {
            when(menuRepository.existsById("x")).thenReturn(false);
            assertThrows(ApplicationException.class, () -> service.deleteMenu("x"));
        }

        @Test
        @DisplayName("Còn menu con")
        void hasChildren() {
            when(menuRepository.existsById("m1")).thenReturn(true);
            when(menuRepository.findAll()).thenReturn(List.of(menu("m2", "kid", "m1", null, null)));
            assertThrows(ApplicationException.class, () -> service.deleteMenu("m1"));
        }

        @Test
        @DisplayName("Menu cốt lõi không được xóa")
        void core() {
            when(menuRepository.existsById("m1")).thenReturn(true);
            when(menuRepository.findAll()).thenReturn(List.of());
            when(menuRepository.findById("m1")).thenReturn(Optional.of(menu("m1", "roles", null, null, null)));
            assertThrows(ApplicationException.class, () -> service.deleteMenu("m1"));
        }

        @Test
        @DisplayName("Xóa thành công cùng quyền liên quan")
        void ok() {
            when(menuRepository.existsById("m1")).thenReturn(true);
            when(menuRepository.findAll()).thenReturn(List.of());
            when(menuRepository.findById("m1")).thenReturn(Optional.of(menu("m1", "abc", null, null, null)));
            Permission mine = new Permission();
            mine.setId("p1");
            mine.setMenuCode("abc");
            Permission other = new Permission();
            other.setId("p2");
            other.setMenuCode("zzz");
            when(permissionRepository.findAll()).thenReturn(List.of(mine, other));
            RolePermission rp1 = new RolePermission();
            rp1.setPermissionId("p1");
            RolePermission rp2 = new RolePermission();
            rp2.setPermissionId("p2");
            when(rolePermissionRepository.findAll()).thenReturn(List.of(rp1, rp2));
            RoleAllowedPermission ap = new RoleAllowedPermission();
            when(allowed.findByPermissionId("p1")).thenReturn(List.of(ap));

            service.deleteMenu("m1");

            verify(rolePermissionRepository).deleteAll(List.of(rp1));
            verify(allowed).deleteAll(List.of(ap));
            verify(menuRepository).deleteById("m1");
            verify(permissionRepository).deleteAll(List.of(mine));
            verify(audit).record("MENU_DELETED", "m1", "abc", "");
        }
    }

    @Nested
    @DisplayName("Cây menu")
    class Tree {
        void tree() {
            Menu root = menu("r", "root", null, null, null);
            Menu leaf1 = menu("l1", "tien-trinh-do-an", "r", "P1", "/a");
            Menu leaf2 = menu("l2", "hidden", "r", "P2", "/b");
            Menu leaf3 = menu("l3", "solo", null, "P1", "/c");
            Menu orphan = menu("o", "orphan", "missing", "P1", "/d");
            Menu emptyParent = menu("e", "empty", null, null, null);
            Menu emptyKid = menu("ek", "ek", "e", "P2", "/e");
            Menu nullPerm = menu("n", "noperm", null, null, "/f");
            when(menuRepository.findByActiveTrueOrderBySortOrderAsc())
                .thenReturn(List.of(root, leaf1, leaf2, leaf3, orphan, emptyParent, emptyKid, nullPerm));
        }

        @Test
        @DisplayName("getMasterMenuTree dựng cây phân cấp")
        void master() {
            tree();
            List<MenuResponse> out = service.getMasterMenuTree();
            assertEquals(4, out.size());
            assertEquals(2, out.getFirst().getChildren().size());
        }

        @Test
        @DisplayName("getUserMenus cho GIẢNG VIÊN: lọc theo quyền và khả năng hiển thị theo loại tài khoản")
        void lecturer() {
            tree();
            when(effectivePermissions.codes("u", "rd")).thenReturn(Set.of("P1"));
            User u = new User();
            u.setUserType("LECTURER");
            when(users.findById("u")).thenReturn(Optional.of(u));
            when(jdbc.queryForList(contains("DISTINCT"), eq(String.class))).thenReturn(List.of("solo", "root"));
            when(jdbc.queryForList(contains("user_type"), eq(String.class), any(Object[].class))).thenReturn(List.of("root"));

            List<MenuResponse> out = service.getUserMenus("u", "rd");

            assertEquals(1, out.size());
            assertEquals("root", out.getFirst().getCode());
            assertEquals(1, out.getFirst().getChildren().size());
            assertNull(out.getFirst().getChildren().getFirst().getDisabled());
        }

        @Test
        @DisplayName("getUserMenus cho SINH VIÊN: khóa tiến trình khi chưa có đồ án")
        void studentLocked() {
            tree();
            when(effectivePermissions.codes("u", null)).thenReturn(Set.of("P1"));
            User u = new User();
            u.setUserType("STUDENT");
            when(users.findById("u")).thenReturn(Optional.of(u));
            when(jdbc.queryForList(anyString(), eq(String.class))).thenReturn(List.of());
            when(jdbc.queryForObject(contains("theses"), eq(Integer.class), any(Object[].class))).thenReturn(0);

            List<MenuResponse> out = service.getUserMenus("u", null);

            MenuResponse progress = out.getFirst().getChildren().getFirst();
            assertTrue(progress.getDisabled());
            verify(jdbc).queryForObject(argThat((String s) -> !s.contains("phase_id")), eq(Integer.class), any(Object[].class));
        }

        @Test
        @DisplayName("getUserMenus cho SINH VIÊN: mở tiến trình khi đã có đồ án (theo đợt)")
        void studentUnlocked() {
            tree();
            when(effectivePermissions.codes("u", "rd")).thenReturn(Set.of("P1"));
            User u = new User();
            u.setUserType("STUDENT");
            when(users.findById("u")).thenReturn(Optional.of(u));
            when(jdbc.queryForList(anyString(), eq(String.class))).thenReturn(List.of());
            when(jdbc.queryForObject(contains("phase_id"), eq(Integer.class), any(Object[].class))).thenReturn(1);

            MenuResponse progress = service.getUserMenus("u", "rd").getFirst().getChildren().getFirst();
            assertFalse(progress.getDisabled());
        }

        @Test
        @DisplayName("getUserMenus: queryForObject trả null được coi là chưa có đồ án")
        void studentNullCount() {
            tree();
            when(effectivePermissions.codes("u", null)).thenReturn(Set.of("P1"));
            User u = new User();
            u.setUserType("STUDENT");
            when(users.findById("u")).thenReturn(Optional.of(u));
            when(jdbc.queryForList(anyString(), eq(String.class))).thenReturn(List.of());
            MenuResponse progress = service.getUserMenus("u", null).getFirst().getChildren().getFirst();
            assertTrue(progress.getDisabled());
        }
    }
}
