package com.example.graduationprocessbe.service.impl;

import com.example.graduationprocessbe.dto.request.CreateUserRequest;
import com.example.graduationprocessbe.dto.request.UpdateUserRequest;
import com.example.graduationprocessbe.dto.response.UserResponse;
import com.example.graduationprocessbe.entity.*;
import com.example.graduationprocessbe.exception.ApplicationException;
import com.example.graduationprocessbe.mapper.UserMapper;
import com.example.graduationprocessbe.mapper.UserMapperImpl;
import com.example.graduationprocessbe.repository.*;
import com.example.graduationprocessbe.service.RbacAuditService;
import com.example.graduationprocessbe.service.RoleMembershipService;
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
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("UserServiceImpl")
class UserServiceImplTest {
    @Mock UserRepository users;
    @Mock UserRoleRepository memberships;
    @Mock RoleRepository roles;
    @Mock DepartmentRepository departments;
    @Mock PasswordEncoder passwords;
    @Spy UserMapper mapper = new UserMapperImpl();
    @Mock RoleMembershipService membershipService;
    @Mock RbacAuditService audit;
    @InjectMocks UserServiceImpl service;

    User user(String id, String type, String status) {
        User u = new User();
        u.setId(id);
        u.setUsername("u" + id);
        u.setEmail(id + "@x.com");
        u.setFullName("N" + id);
        u.setUserType(type);
        u.setStatus(status);
        return u;
    }

    Role role(String id, String code) {
        Role r = new Role();
        r.setId(id);
        r.setRoleCode(code);
        return r;
    }

    UserRole member(String userId, String roleId, String round) {
        UserRole m = new UserRole();
        m.setUserId(userId);
        m.setRoleId(roleId);
        m.setThesisRoundId(round);
        return m;
    }

    @Test
    @DisplayName("getAllUsers gộp vai trò theo người dùng")
    void getAll() {
        Department d = new Department();
        d.setDeptName("Khoa");
        User u1 = user("1", "LECTURER", "ACTIVE");
        u1.setDepartment(d);
        User u2 = user("2", "STUDENT", "ACTIVE");
        when(roles.findAll()).thenReturn(List.of(role("r1", "LECTURER"), role("r2", "ADMIN")));
        when(memberships.findAll()).thenReturn(List.of(member("1", "r1", null), member("1", "r2", null),
            member("1", "r1", "rd"), member("1", "unknown", null)));
        when(users.findAll()).thenReturn(List.of(u1, u2));

        List<UserResponse> out = service.getAllUsers();

        assertEquals(List.of("ADMIN", "LECTURER"), out.get(0).getRoles());
        assertEquals("ADMIN", out.get(0).getRole());
        assertEquals("Khoa", out.get(0).getDepartmentName());
        assertTrue(out.get(1).getRoles().isEmpty());
        assertNull(out.get(1).getRole());
    }

    @Nested
    @DisplayName("createUser")
    class Create {
        CreateUserRequest req() {
            CreateUserRequest r = new CreateUserRequest();
            r.setUsername(" bob ");
            r.setEmail("b@x.com");
            r.setFullName("Bob");
            r.setPassword("secret");
            r.setPhone("  0123 ");
            return r;
        }

        @Test
        @DisplayName("Trùng email hoặc username")
        void duplicate() {
            when(users.existsByEmail("b@x.com")).thenReturn(true);
            assertThrows(ApplicationException.class, () -> service.createUser(req()));
            when(users.existsByEmail("b@x.com")).thenReturn(false);
            when(users.existsByUsername("bob")).thenReturn(true);
            assertThrows(ApplicationException.class, () -> service.createUser(req()));
        }

        @Test
        @DisplayName("Mặc định STUDENT, phone trim, mã hóa mật khẩu")
        void defaults() {
            when(passwords.encode("secret")).thenReturn("H");
            when(memberships.findRoleCodesByUserIdAndRoundId(any(), any())).thenReturn(List.of("STUDENT"));
            UserResponse r = service.createUser(req());
            assertEquals("bob", r.getUsername());
            assertEquals("STUDENT", r.getRole());
            verify(users).save(argThat(u -> "0123".equals(u.getPhone()) && "H".equals(u.getPasswordHash())
                && "STUDENT".equals(u.getUserType())));
            verify(membershipService).add(any(), eq("STUDENT"), isNull());
            verify(membershipService, never()).add(any(), eq("r9"), any());
        }

        @Test
        @DisplayName("Phone trống -> null, userType chuẩn hóa, có khoa và roleId")
        void full() {
            CreateUserRequest r = req();
            r.setPhone("  ");
            r.setUserType(" lecturer ");
            r.setDepartmentId("d1");
            r.setRoleId("r9");
            Department d = new Department();
            when(departments.findById("d1")).thenReturn(Optional.of(d));
            service.createUser(r);
            verify(users).save(argThat(u -> u.getPhone() == null && "LECTURER".equals(u.getUserType()) && u.getDepartment() == d));
            verify(membershipService).add(any(), eq("r9"), isNull());
        }

        @Test
        @DisplayName("Khoa không tồn tại / loại không hợp lệ / roleId rỗng")
        void errors() {
            CreateUserRequest r = req();
            r.setDepartmentId("zz");
            when(departments.findById("zz")).thenReturn(Optional.empty());
            assertThrows(ApplicationException.class, () -> service.createUser(r));

            CreateUserRequest bad = req();
            bad.setUserType("ROBOT");
            assertThrows(ApplicationException.class, () -> service.createUser(bad));

            CreateUserRequest ok = req();
            ok.setPhone(null);
            ok.setDepartmentId(" ");
            ok.setRoleId(" ");
            service.createUser(ok);
            verify(membershipService, times(1)).add(any(), any(), any());
        }
    }

    @Nested
    @DisplayName("updateUser")
    class Update {
        Role admin = role("ra", "ADMIN");

        UpdateUserRequest req(String status, String type) {
            UpdateUserRequest r = new UpdateUserRequest();
            r.setFullName("New");
            r.setEmail("new@x.com");
            r.setPhone(" 09 ");
            r.setStatus(status);
            r.setUserType(type);
            return r;
        }

        void base(User u) {
            when(roles.findByRoleCode("ADMIN")).thenReturn(Optional.of(admin));
            when(roles.lockById("ra")).thenReturn(Optional.of(admin));
            when(users.findById(u.getId())).thenReturn(Optional.of(u));
        }

        @Test
        @DisplayName("Cập nhật thành công")
        void ok() {
            User u = user("1", "STUDENT", "ACTIVE");
            base(u);
            when(memberships.findByUserId("1")).thenReturn(List.of());
            UserResponse r = service.updateUser("1", req("INACTIVE", "STUDENT"));
            assertEquals("New", u.getFullName());
            assertEquals("09", u.getPhone());
            assertEquals("INACTIVE", u.getStatus());
            verify(audit).record(eq("USER_UPDATED"), eq("1"), any(), any());
            assertNotNull(r);
        }

        @Test
        @DisplayName("Phone null giữ nguyên, phone trống xóa")
        void phone() {
            User u = user("1", "STUDENT", "ACTIVE");
            u.setPhone("old");
            base(u);
            UpdateUserRequest r = req("ACTIVE", "STUDENT");
            r.setPhone(null);
            service.updateUser("1", r);
            assertEquals("old", u.getPhone());
            r.setPhone("");
            service.updateUser("1", r);
            assertNull(u.getPhone());
        }

        @Test
        @DisplayName("Không tìm thấy tài khoản")
        void notFound() {
            when(roles.findByRoleCode("ADMIN")).thenReturn(Optional.of(admin));
            when(roles.lockById("ra")).thenReturn(Optional.of(admin));
            when(users.findById("9")).thenReturn(Optional.empty());
            assertThrows(ApplicationException.class, () -> service.updateUser("9", req("ACTIVE", "STUDENT")));
        }

        @Test
        @DisplayName("Email đã tồn tại; email không đổi thì bỏ qua kiểm tra")
        void email() {
            User u = user("1", "STUDENT", "ACTIVE");
            base(u);
            when(users.existsByEmail("new@x.com")).thenReturn(true);
            assertThrows(ApplicationException.class, () -> service.updateUser("1", req("ACTIVE", "STUDENT")));
            UpdateUserRequest same = req("ACTIVE", "STUDENT");
            same.setEmail(u.getEmail());
            assertNotNull(service.updateUser("1", same));
        }

        @Test
        @DisplayName("Không được khóa ADMIN hoạt động cuối cùng")
        void lastAdmin() {
            User u = user("1", "ADMIN", "ACTIVE");
            base(u);
            when(memberships.findByUserId("1")).thenReturn(List.of(member("1", "ra", null)));
            when(memberships.countActiveGlobalAdmins()).thenReturn(1L);
            assertThrows(ApplicationException.class, () -> service.updateUser("1", req("INACTIVE", "ADMIN")));
            when(memberships.countActiveGlobalAdmins()).thenReturn(2L);
            assertNotNull(service.updateUser("1", req("INACTIVE", "ADMIN")));
        }

        @Test
        @DisplayName("Loại không hợp lệ / đổi loại bị từ chối")
        void type() {
            User u = user("1", "STUDENT", "ACTIVE");
            base(u);
            assertThrows(ApplicationException.class, () -> service.updateUser("1", req("ACTIVE", "ROBOT")));
            assertThrows(ApplicationException.class, () -> service.updateUser("1", req("ACTIVE", "LECTURER")));
        }

        @Test
        @DisplayName("Có vai trò giảng viên thì không đổi sang loại khác")
        void lecturerRole() {
            User u = user("1", "ADMIN", "ACTIVE");
            base(u);
            when(memberships.findByUserId("1")).thenReturn(List.of(member("1", "rl", null), member("1", "rs", null)));
            when(roles.findById("rl")).thenReturn(Optional.of(role("rl", "LECTURER")));
            when(roles.findById("rs")).thenReturn(Optional.empty());
            assertThrows(ApplicationException.class, () -> service.updateUser("1", req("ACTIVE", "ADMIN")));
        }
    }

    @Test
    @DisplayName("Gán và gỡ vai trò ủy quyền cho RoleMembershipService")
    void delegate() {
        service.assignRoleToUser("u", "r", "rd");
        service.removeRoleFromUser("u", "r");
        verify(membershipService).add("u", "r", "rd");
        verify(membershipService).removeAll("u", "r");
    }
}
