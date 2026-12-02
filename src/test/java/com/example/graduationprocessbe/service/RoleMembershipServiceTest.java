package com.example.graduationprocessbe.service;

import com.example.graduationprocessbe.entity.*;
import com.example.graduationprocessbe.exception.ApplicationException;
import com.example.graduationprocessbe.repository.*;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("RoleMembershipService")
class RoleMembershipServiceTest {
    @Mock RoleRepository roles;
    @Mock UserRepository users;
    @Mock UserRoleRepository memberships;
    @Mock ThesisRoundRepository rounds;
    @Mock RbacAuditService audit;
    @Mock RolePermissionRepository rolePermissions;
    @Mock PermissionRepository permissions;

    RoleMembershipService service;

    @BeforeEach
    void setUp() {
        service = new RoleMembershipService(roles, users, memberships, rounds, audit, rolePermissions, permissions);
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    Role role(String id, String code) {
        Role r = new Role();
        r.setId(id);
        r.setRoleCode(code);
        when(roles.findById(id)).thenReturn(Optional.of(r));
        when(roles.findByRoleCode(code)).thenReturn(Optional.of(r));
        when(roles.lockById(id)).thenReturn(Optional.of(r));
        return r;
    }

    User user(String id, String type, String status) {
        User u = new User();
        u.setId(id);
        u.setUserType(type);
        u.setStatus(status);
        when(users.findById(id)).thenReturn(Optional.of(u));
        return u;
    }

    UserRole membership(String id, String userId, String roleId, String roundId) {
        UserRole m = new UserRole(userId, roleId, roundId);
        m.setId(id);
        when(memberships.findById(id)).thenReturn(Optional.of(m));
        return m;
    }

    void loginWith(String... authorities) {
        var list = java.util.Arrays.stream(authorities).map(SimpleGrantedAuthority::new).toList();
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken("me", "x", list));
    }

    @Nested
    @DisplayName("add")
    class Add {
        @Test
        @DisplayName("Given vai trò không tồn tại When gán Then báo lỗi")
        void unknownRole() {
            when(roles.findById("x")).thenReturn(Optional.empty());
            when(roles.findByRoleCode("x")).thenReturn(Optional.empty());
            assertThrows(ApplicationException.class, () -> service.add("u", "x", null));
        }

        @Test
        @DisplayName("Given tài khoản không tồn tại When gán Then báo lỗi")
        void unknownUser() {
            role("r1", "STUDENT");
            when(users.findById("u")).thenReturn(Optional.empty());
            assertThrows(ApplicationException.class, () -> service.add("u", "r1", null));
        }

        @Test
        @DisplayName("Given vai trò không hợp với loại hồ sơ When gán Then báo lỗi")
        void incompatible() {
            role("r1", "LECTURER");
            user("u", "STUDENT", "ACTIVE");
            assertThrows(ApplicationException.class, () -> service.add("u", "r1", null));
            user("v", "OTHER", "ACTIVE");
            assertThrows(ApplicationException.class, () -> service.add("v", "r1", null));
        }

        @Test
        @DisplayName("Given ADMIN gắn theo đợt When gán Then báo lỗi")
        void adminScoped() {
            role("a", "ADMIN");
            user("u", "ADMIN", "ACTIVE");
            assertThrows(ApplicationException.class, () -> service.add("u", "a", "round"));
        }

        @Test
        @DisplayName("Given người gán không phải ADMIN When gán ADMIN Then bị cấm")
        void adminByNonAdmin() {
            role("a", "ADMIN");
            user("u", "ADMIN", "ACTIVE");
            loginWith("ROLE_LECTURER");
            var ex = assertThrows(ApplicationException.class, () -> service.add("u", "a", null));
            assertEquals("FORBIDDEN", ex.getErrorCode());
        }

        @Test
        @DisplayName("Given ADMIN hợp lệ When gán toàn hệ thống Then lưu và ghi audit")
        void adminSuccess() {
            role("a", "ADMIN");
            user("u", "ADMIN", "ACTIVE");
            loginWith("ROLE_ADMIN");
            service.add("u", "a", null);
            verify(memberships).save(any(UserRole.class));
            verify(audit).record(eq("ROLE_ASSIGNED"), eq("u"), any(), any());
        }

        @Test
        @DisplayName("Given đợt không tồn tại hoặc ngừng When gán Then báo lỗi")
        void inactiveRound() {
            role("c", "COMMITTEE");
            user("u", "LECTURER", "ACTIVE");
            when(rounds.findById("r")).thenReturn(Optional.empty());
            assertThrows(ApplicationException.class, () -> service.add("u", "c", "r"));
            ThesisRound off = new ThesisRound();
            off.setActive(false);
            when(rounds.findById("r")).thenReturn(Optional.of(off));
            assertThrows(ApplicationException.class, () -> service.add("u", "c", "r"));
        }

        @Test
        @DisplayName("Given hội đồng trong đợt hoạt động When gán Then tự gán thêm vai trò giảng viên")
        void committeeAddsLecturer() {
            role("c", "COMMITTEE");
            role("l", "LECTURER");
            user("u", "LECTURER", "ACTIVE");
            ThesisRound on = new ThesisRound();
            on.setActive(true);
            when(rounds.findById("r")).thenReturn(Optional.of(on));
            service.add("u", "c", "r");
            verify(memberships, times(2)).save(any(UserRole.class));
        }

        @Test
        @DisplayName("Given đã có vai trò When gán lại Then không lưu trùng")
        void duplicate() {
            role("s", "STUDENT");
            user("u", "STUDENT", "ACTIVE");
            UserRole existing = new UserRole("u", "s", null);
            when(memberships.findByUserId("u")).thenReturn(List.of(existing));
            service.add("u", "s", null);
            verify(memberships, never()).save(any());
        }

        @Test
        @DisplayName("Given người gán thường và vai trò vượt quyền When gán Then bị cấm")
        void delegationExceeded() {
            Role r = role("s", "STUDENT");
            user("u", "STUDENT", "ACTIVE");
            loginWith("VIEW_A");
            RolePermission rp = new RolePermission(r.getId(), "p1");
            when(rolePermissions.findByRoleId("s")).thenReturn(List.of(rp));
            Permission needed = new Permission();
            needed.setCode("VIEW_B");
            needed.setEnabled(true);
            when(permissions.findAllById(any())).thenReturn(List.of(needed));
            assertThrows(ApplicationException.class, () -> service.add("u", "s", null));
        }

        @Test
        @DisplayName("Given người gán thường và vai trò trong phạm vi When gán Then thành công")
        void delegationWithinScope() {
            role("s", "STUDENT");
            user("u", "STUDENT", "ACTIVE");
            loginWith("VIEW_A");
            Permission ok = new Permission();
            ok.setCode("VIEW_A");
            ok.setEnabled(true);
            Permission off = new Permission();
            off.setCode("VIEW_Z");
            off.setEnabled(false);
            when(permissions.findAllById(any())).thenReturn(List.of(ok, off));
            service.add("u", "s", null);
            verify(memberships).save(any(UserRole.class));
        }
    }

    @Nested
    @DisplayName("remove")
    class Remove {
        @Test
        @DisplayName("Given thành viên không tồn tại When gỡ Then báo lỗi")
        void notFound() {
            when(memberships.findById("m")).thenReturn(Optional.empty());
            assertThrows(ApplicationException.class, () -> service.remove("m"));
        }

        @Test
        @DisplayName("Given người gỡ không phải ADMIN When gỡ ADMIN Then bị cấm")
        void adminByNonAdmin() {
            role("a", "ADMIN");
            membership("m", "u", "a", null);
            loginWith("ROLE_STAFF");
            assertThrows(ApplicationException.class, () -> service.remove("m"));
        }

        @Test
        @DisplayName("Given ADMIN hoạt động cuối cùng When gỡ Then báo lỗi")
        void lastAdmin() {
            role("a", "ADMIN");
            membership("m", "u", "a", null);
            user("u", "ADMIN", "ACTIVE");
            when(memberships.countActiveGlobalAdmins()).thenReturn(1L);
            assertThrows(ApplicationException.class, () -> service.remove("m"));
        }

        @Test
        @DisplayName("Given còn ADMIN khác nhưng là vai trò nền When gỡ Then vẫn bị chặn")
        void baseRoleBlocked() {
            role("a", "ADMIN");
            membership("m", "u", "a", null);
            user("u", "ADMIN", "ACTIVE");
            when(memberships.countActiveGlobalAdmins()).thenReturn(2L);
            assertThrows(ApplicationException.class, () -> service.remove("m"));
        }

        @Test
        @DisplayName("Given còn vai trò Khoa/Hội đồng When gỡ giảng viên Then báo lỗi")
        void lecturerWithSupplementary() {
            role("l", "LECTURER");
            Role c = role("c", "COMMITTEE");
            membership("m", "u", "l", null);
            when(roles.findAll()).thenReturn(List.of(c));
            when(memberships.findByUserId("u")).thenReturn(List.of(new UserRole("u", "c", "r1")));
            assertThrows(ApplicationException.class, () -> service.remove("m"));
        }

        @Test
        @DisplayName("Given giảng viên theo đợt không có vai trò phụ trong đợt When gỡ Then xoá")
        void lecturerScopedRemoved() {
            role("l", "LECTURER");
            Role c = role("c", "COMMITTEE");
            UserRole m = membership("m", "u", "l", "r1");
            when(roles.findAll()).thenReturn(List.of(c));
            when(memberships.findByUserId("u")).thenReturn(List.of(new UserRole("u", "c", "r2")));
            service.remove("m");
            verify(memberships).delete(m);
            verify(audit).record(eq("ROLE_REMOVED"), eq("u"), any(), any());
        }

        @Test
        @DisplayName("Given sinh viên vai trò nền When gỡ Then báo lỗi")
        void studentBase() {
            role("s", "STUDENT");
            membership("m", "u", "s", null);
            assertThrows(ApplicationException.class, () -> service.remove("m"));
        }

        @Test
        @DisplayName("Given ADMIN không hoạt động và có ADMIN khác When gỡ Then đi tiếp tới kiểm tra vai trò nền")
        void inactiveAdmin() {
            role("a", "ADMIN");
            membership("m", "u", "a", "r");
            user("u", "ADMIN", "LOCKED");
            when(memberships.countActiveGlobalAdmins()).thenReturn(1L);
            assertDoesNotThrow(() -> service.remove("m"));
            verify(memberships).delete(any(UserRole.class));
        }
    }

    @Nested
    @DisplayName("removeAll và compatible")
    class RemoveAll {
        @Test
        @DisplayName("Given vai trò không tồn tại When gỡ tất cả Then báo lỗi")
        void unknownRole() {
            when(roles.findById("x")).thenReturn(Optional.empty());
            when(roles.findByRoleCode("x")).thenReturn(Optional.empty());
            assertThrows(ApplicationException.class, () -> service.removeAll("u", "x"));
        }

        @Test
        @DisplayName("Given nhiều thành viên cùng vai trò When gỡ tất cả Then gỡ từng thành viên")
        void removesEach() {
            role("c", "COMMITTEE");
            UserRole m1 = membership("m1", "u", "c", "r1");
            UserRole m2 = membership("m2", "u", "c", "r2");
            when(memberships.findByUserId("u")).thenReturn(List.of(m1, m2, new UserRole("u", "other", null)));
            service.removeAll("u", "COMMITTEE");
            verify(memberships).delete(m1);
            verify(memberships).delete(m2);
        }

        @Test
        @DisplayName("Given các cặp loại hồ sơ/vai trò When kiểm tra tương thích Then đúng quy tắc")
        void compatible() {
            assertTrue(RoleMembershipService.compatible("STUDENT", "STUDENT"));
            assertTrue(RoleMembershipService.compatible("ADMIN", "ADMIN"));
            assertTrue(RoleMembershipService.compatible("LECTURER", "COMMITTEE"));
            assertFalse(RoleMembershipService.compatible("STUDENT", "ADMIN"));
            assertFalse(RoleMembershipService.compatible("X", "ADMIN"));
        }
    }
}
