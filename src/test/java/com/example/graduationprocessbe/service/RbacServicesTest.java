package com.example.graduationprocessbe.service;

import com.example.graduationprocessbe.dto.request.UpdateMenuRequest;
import com.example.graduationprocessbe.entity.*;
import com.example.graduationprocessbe.exception.ApplicationException;
import com.example.graduationprocessbe.mapper.MenuMapper;
import com.example.graduationprocessbe.repository.*;
import com.example.graduationprocessbe.security.CustomUserDetails;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("Dịch vụ phân quyền (RBAC)")
class RbacServicesTest {

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    static Permission perm(String id, String code, String menu, String action, Boolean enabled) {
        Permission p = new Permission();
        p.setId(id);
        p.setCode(code);
        p.setMenuCode(menu);
        p.setAction(action);
        p.setEnabled(enabled);
        return p;
    }

    static Menu menu(String id, String code, String parent, String path, String permissionCode) {
        Menu m = new Menu();
        m.setId(id);
        m.setCode(code);
        m.setParentId(parent);
        m.setPath(path);
        m.setPermissionCode(permissionCode);
        return m;
    }

    @Nested
    @DisplayName("PermissionPolicy")
    class PolicyTests {
        final Permission view = perm("p1", "VIEW_X", "X", "VIEW", true);
        final Permission edit = perm("p2", "EDIT_X", "X", "EDIT", true);
        final Permission disabled = perm("p3", "OFF", "Y", "VIEW", false);
        final Permission plain = perm("p4", "PLAIN", null, null, true);
        final List<Permission> all = List.of(view, edit, disabled, plain);
        final List<Menu> menus = List.of(menu("m1", "X", null, "/x", "VIEW_X"));

        @Test
        @DisplayName("Given danh sách null When chuẩn hoá Then báo lỗi")
        void nullRequested() {
            assertThrows(ApplicationException.class, () -> PermissionPolicy.normalize(null, all, menus));
        }

        @Test
        @DisplayName("Given quyền không tồn tại When chuẩn hoá Then báo lỗi")
        void unknownPermission() {
            assertThrows(ApplicationException.class, () -> PermissionPolicy.normalize(List.of("zzz"), all, menus));
        }

        @Test
        @DisplayName("Given quyền bị tắt When chuẩn hoá Then báo lỗi")
        void disabledPermission() {
            assertThrows(ApplicationException.class, () -> PermissionPolicy.normalize(List.of("p3"), all, menus));
        }

        @Test
        @DisplayName("Given thao tác thiếu quyền xem When chuẩn hoá Then báo lỗi")
        void actionWithoutView() {
            assertThrows(ApplicationException.class, () -> PermissionPolicy.normalize(List.of("p2"), all, menus));
        }

        @Test
        @DisplayName("Given thao tác thuộc menu không tồn tại When chuẩn hoá Then báo lỗi")
        void actionWithUnknownMenu() {
            assertThrows(ApplicationException.class, () -> PermissionPolicy.normalize(List.of("p2"), all, List.of()));
        }

        @Test
        @DisplayName("Given đủ quyền xem + thao tác + quyền không menu When chuẩn hoá Then trả về danh sách duy nhất")
        void valid() {
            List<String> result = PermissionPolicy.normalize(List.of("p1", "p2", "p4", "p1"), all, menus);
            assertEquals(List.of("p1", "p2", "p4"), result);
        }
    }

    @Nested
    @DisplayName("EffectivePermissionService")
    class EffectiveTests {
        @Mock UserRoleRepository memberships;
        @Mock PermissionRepository permissions;
        @Mock UserPermissionDenyRepository denies;

        EffectivePermissionService service() {
            return new EffectivePermissionService(memberships, permissions, denies);
        }

        UserPermissionDeny deny(String permissionId, String roundId) {
            UserPermissionDeny d = new UserPermissionDeny();
            d.setPermissionId(permissionId);
            d.setThesisRoundId(roundId);
            return d;
        }

        @Test
        @DisplayName("Given ADMIN toàn hệ thống When lấy quyền Then nhận mọi quyền đang bật và bỏ qua deny")
        void adminGetsAllEnabled() {
            when(memberships.findRoleCodesByUserIdAndRoundId("u", null)).thenReturn(List.of("ADMIN"));
            when(permissions.findAll()).thenReturn(List.of(perm("1", "A", "X", "VIEW", true), perm("2", "B", null, null, false)));
            assertTrue(service().isGlobalAdmin("u"));
            assertEquals(Set.of("A"), service().codes("u", "r"));
            verify(denies, never()).findByUserId(any());
        }

        @Test
        @DisplayName("Given người dùng thường có deny toàn cục và theo đợt When lấy quyền Then loại các quyền bị chặn")
        void deniesApplied() {
            when(memberships.findRoleCodesByUserIdAndRoundId("u", null)).thenReturn(List.of("LECTURER"));
            when(memberships.findPermissionCodesByUserIdAndRoundId("u", "r1")).thenReturn(Set.of("VIEW_X", "EDIT_X", "VIEW_Y"));
            when(permissions.findAll()).thenReturn(List.of(
                    perm("1", "VIEW_X", "X", "VIEW", true), perm("2", "EDIT_X", "X", "EDIT", true),
                    perm("3", "VIEW_Y", "Y", "VIEW", true), perm("4", "EDIT_Y", "Y", "EDIT", true)));
            when(denies.findByUserId("u")).thenReturn(List.of(deny("3", null), deny("4", "other")));
            Set<String> codes = service().codes("u", "r1");
            assertEquals(Set.of("VIEW_X", "EDIT_X"), codes);

            when(denies.findByUserId("u")).thenReturn(List.of(deny("1", "r1")));
            assertEquals(Set.of("VIEW_Y"), service().codes("u", "r1"));
        }

        @Test
        @DisplayName("Given thao tác không còn quyền xem When applyDenies Then thao tác bị gỡ")
        void applyDeniesDropsOrphanActions() {
            List<Permission> catalogue = List.of(perm("1", "VIEW_X", "X", "VIEW", true), perm("2", "EDIT_X", "X", "EDIT", true));
            Set<String> result = EffectivePermissionService.applyDenies(Set.of("VIEW_X", "EDIT_X"), Set.of("1"), catalogue);
            assertTrue(result.isEmpty());
        }

        @Test
        @DisplayName("Given danh sách vai trò When tìm vai trò chính Then theo thứ tự ưu tiên")
        void primaryRole() {
            assertEquals("ADMIN", EffectivePermissionService.primaryRole(List.of("STUDENT", "ADMIN")));
            assertEquals("X", EffectivePermissionService.primaryRole(List.of("X", "Y")));
            assertNull(EffectivePermissionService.primaryRole(List.of()));
        }
    }

    @Nested
    @DisplayName("RbacAuditService")
    class AuditTests {
        @Mock AuditLogRepository logs;
        @Mock UserRepository users;

        @Test
        @DisplayName("Given chưa đăng nhập When ghi audit Then bỏ qua")
        void noAuth() {
            new RbacAuditService(logs, users).record("A", "t", 1, 2);
            verifyNoInteractions(logs);
        }

        @Test
        @DisplayName("Given principal không phải CustomUserDetails When ghi audit Then bỏ qua")
        void otherPrincipal() {
            SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken("anon", "x", List.of()));
            new RbacAuditService(logs, users).record("A", "t", 1, 2);
            verifyNoInteractions(logs);
        }

        @Test
        @DisplayName("Given người dùng đăng nhập When ghi audit Then lưu bản ghi RBAC")
        void recorded() {
            var principal = new CustomUserDetails("u1", "name", "pw", "Full", "e@x.vn", "ADMIN", "ACTIVE",
                    List.of("ADMIN"), Set.of(), List.of());
            SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(principal, "x", List.of()));
            User ref = new User();
            when(users.getReferenceById("u1")).thenReturn(ref);
            new RbacAuditService(logs, users).record("ACT", "target", List.of("b"), List.of("a"));
            ArgumentCaptor<AuditLog> captor = ArgumentCaptor.forClass(AuditLog.class);
            verify(logs).save(captor.capture());
            assertEquals("ACT", captor.getValue().getActionName());
            assertEquals("RBAC", captor.getValue().getStepName());
            assertSame(ref, captor.getValue().getActor());
            assertEquals("target", captor.getValue().getPayload().get("target"));
        }
    }

    @Nested
    @DisplayName("RbacSetupService")
    class SetupTests {
        @Mock RoleService roles;
        @Mock MenuService menus;
        @Mock UserService users;
        @Mock PermissionService permissions;
        @Mock MenuRepository menuRepository;
        @Mock MenuMapper menuMapper;
        @Mock UserRoleRepository memberships;
        @Mock RoleMembershipService membershipService;
        @Mock ThesisRoundRepository rounds;

        RbacSetupService service() {
            return new RbacSetupService(roles, menus, users, permissions, menuRepository, menuMapper, memberships,
                    membershipService, rounds);
        }

        @Test
        @DisplayName("Given có VIEW_USERS When lấy snapshot Then trả đủ người dùng, thành viên và đợt")
        void snapshotWithUsers() {
            UserRole ur = new UserRole("u", "r", "round");
            ur.setId("m1");
            ThesisRound round = new ThesisRound();
            round.setId("round");
            round.setName("Đợt 1");
            round.setActive(true);
            when(memberships.findAll()).thenReturn(List.of(ur));
            when(rounds.findAll()).thenReturn(List.of(round));
            var auth = new UsernamePasswordAuthenticationToken("a", "x", List.of(new SimpleGrantedAuthority("VIEW_USERS")));
            Map<String, Object> result = service().snapshot(auth);
            assertEquals(List.of(new RbacSetupService.Membership("m1", "u", "r", "round")), result.get("memberships"));
            assertEquals(List.of(new RbacSetupService.Round("round", "Đợt 1", true)), result.get("rounds"));
            assertEquals(List.of("VIEW_USERS"), result.get("ownPermissions"));
        }

        @Test
        @DisplayName("Given không có VIEW_USERS When lấy snapshot Then ẩn người dùng/thành viên/đợt")
        void snapshotWithoutUsers() {
            var auth = new UsernamePasswordAuthenticationToken("a", "x", List.of(new SimpleGrantedAuthority("OTHER")));
            Map<String, Object> result = service().snapshot(auth);
            assertEquals(List.of(), result.get("users"));
            assertEquals(List.of(), result.get("memberships"));
            assertEquals(List.of(), result.get("rounds"));
            verify(users, never()).getAllUsers();
        }

        @Test
        @DisplayName("Given các thao tác quản trị When gọi Then uỷ quyền cho dịch vụ tương ứng")
        void delegates() {
            var svc = service();
            svc.addMember("u", "r", "x");
            svc.removeMember("m");
            svc.removeMembers("u", "r");
            UpdateMenuRequest request = new UpdateMenuRequest();
            svc.configureMenu("id", request);
            verify(membershipService).add("u", "r", "x");
            verify(membershipService).remove("m");
            verify(membershipService).removeAll("u", "r");
            verify(menus).updateMenu("id", request);
        }
    }

    @Nested
    @DisplayName("UserPermissionService")
    class UserPermissionTests {
        @Mock UserPermissionDenyRepository denies;
        @Mock PermissionRepository permissions;
        @Mock MenuRepository menus;
        @Mock UserRepository users;
        @Mock ThesisRoundRepository rounds;
        @Mock EffectivePermissionService effective;
        @Mock RbacAuditService audit;
        @Mock JdbcTemplate jdbc;

        UserPermissionService service() {
            return new UserPermissionService(denies, permissions, menus, users, rounds, effective, audit, jdbc);
        }

        @Test
        @DisplayName("Given tài khoản/đợt không tồn tại When snapshot Then báo lỗi")
        void validateFails() {
            when(users.existsById("u")).thenReturn(false);
            assertThrows(IllegalArgumentException.class, () -> service().snapshot("u", null));
            when(users.existsById("u")).thenReturn(true);
            when(rounds.existsById("r")).thenReturn(false);
            assertThrows(IllegalArgumentException.class, () -> service().snapshot("u", "r"));
        }

        @Test
        @DisplayName("Given deny toàn cục và theo đợt When snapshot Then tách đúng hai nhóm")
        void snapshot() {
            when(users.existsById("u")).thenReturn(true);
            when(rounds.existsById("r")).thenReturn(true);
            when(jdbc.queryForObject(contains("permissions_version"), eq(Long.class), any(Object[].class))).thenReturn(3L);
            UserPermissionDeny scoped = new UserPermissionDeny();
            scoped.setPermissionId("p1");
            scoped.setThesisRoundId("r");
            UserPermissionDeny global = new UserPermissionDeny();
            global.setPermissionId("p2");
            when(denies.findByUserId("u")).thenReturn(List.of(scoped, global));
            when(effective.isGlobalAdmin("u")).thenReturn(false);
            var snap = service().snapshot("u", "r");
            assertEquals(3L, snap.version());
            assertEquals(List.of("p1"), snap.deniedPermissionIds());
            assertEquals(List.of("p2"), snap.globalDeniedPermissionIds());
            assertFalse(snap.protectedAdmin());
        }

        @Test
        @DisplayName("Given ADMIN hệ thống When cập nhật Then từ chối")
        void updateAdminRejected() {
            when(users.existsById("u")).thenReturn(true);
            when(jdbc.queryForObject(contains("FOR UPDATE"), eq(Long.class), any(Object[].class))).thenReturn(1L);
            when(effective.isGlobalAdmin("u")).thenReturn(true);
            assertThrows(IllegalArgumentException.class, () -> service().update("u", null, List.of(), 1L));
        }

        @Test
        @DisplayName("Given phiên bản cũ When cập nhật Then báo xung đột")
        void updateStale() {
            when(users.existsById("u")).thenReturn(true);
            when(jdbc.queryForObject(contains("FOR UPDATE"), eq(Long.class), any(Object[].class))).thenReturn(2L);
            assertThrows(ApplicationException.class, () -> service().update("u", null, List.of(), 1L));
        }

        @Test
        @DisplayName("Given quyền không thuộc menu màn hình When cập nhật Then báo lỗi")
        void updateUnsupported() {
            when(users.existsById("u")).thenReturn(true);
            when(jdbc.queryForObject(contains("FOR UPDATE"), eq(Long.class), any(Object[].class))).thenReturn(1L);
            when(menus.findAll()).thenReturn(List.of(menu("m1", "X", null, "/x", null)));
            when(permissions.findAll()).thenReturn(List.of(perm("p1", "EDIT_X", "X", "EDIT", true)));
            assertThrows(IllegalArgumentException.class, () -> service().update("u", null, List.of("other"), 1L));
        }

        @Test
        @DisplayName("Given danh sách hợp lệ When cập nhật Then thay deny cũ, tăng version và ghi audit")
        void updateSuccess() {
            when(users.existsById("u")).thenReturn(true);
            when(rounds.existsById("r")).thenReturn(true);
            when(jdbc.queryForObject(contains("FOR UPDATE"), eq(Long.class), any(Object[].class))).thenReturn(1L);
            when(jdbc.queryForObject(eq("SELECT permissions_version FROM users WHERE id=?"), eq(Long.class), any(Object[].class))).thenReturn(2L);
            when(menus.findAll()).thenReturn(List.of(
                    menu("parent", "P", null, "/p", null), menu("m1", "X", "parent", "/x", null),
                    menu("m2", "NOURL", null, null, null)));
            when(permissions.findAll()).thenReturn(List.of(perm("p1", "EDIT_X", "X", "EDIT", true),
                    perm("p2", "OLD", "NOURL", "EDIT", true)));
            UserPermissionDeny old = new UserPermissionDeny();
            old.setPermissionId("old");
            old.setThesisRoundId("r");
            when(denies.findByUserId("u")).thenReturn(List.of(old));
            var snap = service().update("u", "r", List.of("p1"), 1L);
            assertEquals(2L, snap.version());
            verify(denies).deleteAll(List.of(old));
            ArgumentCaptor<UserPermissionDeny> captor = ArgumentCaptor.forClass(UserPermissionDeny.class);
            verify(denies).save(captor.capture());
            assertEquals("p1", captor.getValue().getPermissionId());
            verify(jdbc).update(contains("permissions_version+1"), any(Object[].class));
            verify(audit).record(eq("USER_PERMISSION_DENIES_UPDATED"), eq("u"), any(), any());
        }
    }
}
