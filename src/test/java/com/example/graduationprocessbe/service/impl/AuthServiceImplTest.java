package com.example.graduationprocessbe.service.impl;

import com.example.graduationprocessbe.dto.request.CreateUserRequest;
import com.example.graduationprocessbe.dto.request.LoginRequest;
import com.example.graduationprocessbe.dto.response.LoginResponse;
import com.example.graduationprocessbe.dto.response.UserResponse;
import com.example.graduationprocessbe.entity.Department;
import com.example.graduationprocessbe.entity.Role;
import com.example.graduationprocessbe.entity.User;
import com.example.graduationprocessbe.entity.UserRole;
import com.example.graduationprocessbe.repository.DepartmentRepository;
import com.example.graduationprocessbe.repository.RoleRepository;
import com.example.graduationprocessbe.repository.UserRepository;
import com.example.graduationprocessbe.repository.UserRoleRepository;
import com.example.graduationprocessbe.security.JwtTokenProvider;
import com.example.graduationprocessbe.service.EffectivePermissionService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("AuthServiceImpl")
class AuthServiceImplTest {
    @Mock AuthenticationManager authenticationManager;
    @Mock JwtTokenProvider jwt;
    @Mock UserRepository users;
    @Mock DepartmentRepository departments;
    @Mock UserRoleRepository userRoles;
    @Mock EffectivePermissionService permissions;
    @Mock PasswordEncoder encoder;
    @Mock RoleRepository roles;
    @InjectMocks AuthServiceImpl service;

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    User user(Department d) {
        User u = new User();
        u.setId("u1");
        u.setUsername("alice");
        u.setEmail("a@x.com");
        u.setFullName("Alice");
        u.setDepartment(d);
        return u;
    }

    @Test
    @DisplayName("Logout thu hồi token và xóa context")
    void logout() {
        SecurityContextHolder.getContext().setAuthentication(mock(Authentication.class));
        service.logout("tok");
        verify(jwt).revokeToken("tok");
        assertNull(SecurityContextHolder.getContext().getAuthentication());
    }

    @Nested
    @DisplayName("login")
    class Login {
        LoginRequest req() {
            LoginRequest r = new LoginRequest();
            r.setUsername("alice");
            r.setPassword("pw");
            return r;
        }

        @Test
        @DisplayName("Đăng nhập thành công có khoa")
        void ok() {
            Department d = new Department();
            d.setId("d1");
            d.setDeptCode("C");
            d.setDeptName("N");
            when(authenticationManager.authenticate(any())).thenReturn(mock(Authentication.class));
            when(users.findByUsername("alice")).thenReturn(Optional.of(user(d)));
            when(jwt.generateTokenByUserId("u1")).thenReturn("JWT");
            when(userRoles.findRoleCodesByUserIdAndRoundId("u1", null)).thenReturn(List.of("STUDENT", "ADMIN"));
            when(permissions.codes("u1", null)).thenReturn(Set.of("p"));

            LoginResponse r = service.login(req());

            assertEquals("JWT", r.getAccessToken());
            assertEquals("ADMIN", r.getUser().getRole());
            assertEquals("N", r.getUser().getDepartmentName());
            assertEquals("C", r.getUser().getDepartment().getDeptCode());
        }

        @Test
        @DisplayName("Đăng nhập không có khoa")
        void noDepartment() {
            when(authenticationManager.authenticate(any())).thenReturn(mock(Authentication.class));
            when(users.findByUsername("alice")).thenReturn(Optional.of(user(null)));
            when(userRoles.findRoleCodesByUserIdAndRoundId("u1", null)).thenReturn(List.of());
            LoginResponse r = service.login(req());
            assertNull(r.getUser().getDepartment());
        }

        @Test
        @DisplayName("Không thấy user thì lỗi")
        void notFound() {
            when(authenticationManager.authenticate(any())).thenReturn(mock(Authentication.class));
            when(users.findByUsername("alice")).thenReturn(Optional.empty());
            assertThrows(RuntimeException.class, () -> service.login(req()));
        }
    }

    @Nested
    @DisplayName("register")
    class Register {
        CreateUserRequest req(String dept) {
            CreateUserRequest r = new CreateUserRequest();
            r.setUsername(" bob ");
            r.setEmail("b@x.com");
            r.setFullName("Bob");
            r.setPassword("secret");
            r.setDepartmentId(dept);
            return r;
        }

        @Test
        @DisplayName("Trùng username")
        void dupUsername() {
            when(users.existsByUsername("bob")).thenReturn(true);
            assertThrows(RuntimeException.class, () -> service.register(req(null)));
        }

        @Test
        @DisplayName("Trùng email")
        void dupEmail() {
            when(users.existsByEmail("b@x.com")).thenReturn(true);
            assertThrows(RuntimeException.class, () -> service.register(req(null)));
        }

        @Test
        @DisplayName("Khoa không tồn tại")
        void deptMissing() {
            when(departments.findById("d9")).thenReturn(Optional.empty());
            assertThrows(RuntimeException.class, () -> service.register(req("d9")));
        }

        @Test
        @DisplayName("Đăng ký thành công với khoa, gán vai trò STUDENT")
        void ok() {
            Department d = new Department();
            d.setDeptName("N");
            when(departments.findById("d1")).thenReturn(Optional.of(d));
            when(encoder.encode("secret")).thenReturn("HASH");
            when(users.save(any(User.class))).thenAnswer(i -> {
                User u = i.getArgument(0);
                u.setId("u2");
                return u;
            });
            Role student = new Role();
            student.setId("r1");
            when(roles.findByRoleCode("STUDENT")).thenReturn(Optional.of(student));

            UserResponse r = service.register(req("d1"));

            assertEquals("bob", r.getUsername());
            ArgumentCaptor<UserRole> cap = ArgumentCaptor.forClass(UserRole.class);
            verify(userRoles).save(cap.capture());
            assertEquals("r1", cap.getValue().getRoleId());
            assertEquals("u2", cap.getValue().getUserId());
        }

        @Test
        @DisplayName("Đăng ký không có khoa")
        void okNoDept() {
            when(users.save(any(User.class))).thenAnswer(i -> i.getArgument(0));
            when(roles.findByRoleCode("STUDENT")).thenReturn(Optional.of(new Role()));
            assertNotNull(service.register(req(null)));
        }
    }

    @Test
    @DisplayName("getCurrentUser")
    void current() {
        when(users.findById("u1")).thenReturn(Optional.of(user(null)));
        when(users.findById("x")).thenReturn(Optional.empty());
        assertEquals("alice", service.getCurrentUser("u1").getUsername());
        assertThrows(RuntimeException.class, () -> service.getCurrentUser("x"));
    }
}
