package com.example.graduationprocessbe.security;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.example.graduationprocessbe.entity.RevokedToken;
import com.example.graduationprocessbe.entity.User;
import com.example.graduationprocessbe.repository.RevokedTokenRepository;
import com.example.graduationprocessbe.repository.UserRepository;
import com.example.graduationprocessbe.repository.UserRoleRepository;
import com.example.graduationprocessbe.service.EffectivePermissionService;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import jakarta.servlet.FilterChain;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("Lớp bảo mật: JWT, UserDetails")
class SecurityLayerTest {

    private static final String SECRET = "unit-test-secret-key-that-is-long-enough-for-hs256-0123456789";

    @Mock RevokedTokenRepository revoked;
    @Mock UserRepository userRepository;
    @Mock UserRoleRepository userRoleRepository;
    @Mock EffectivePermissionService permissions;
    @Mock FilterChain chain;

    JwtTokenProvider provider;
    CustomUserDetailsService detailsService;
    JwtAuthenticationFilter filter;

    @BeforeEach
    void setUp() {
        provider = new JwtTokenProvider(revoked);
        ReflectionTestUtils.setField(provider, "jwtSecret", SECRET);
        ReflectionTestUtils.setField(provider, "jwtExpiration", 60_000L);
        detailsService = new CustomUserDetailsService(userRepository, userRoleRepository, permissions);
        filter = new JwtAuthenticationFilter(provider, detailsService);
        SecurityContextHolder.clearContext();
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    private User user(String status) {
        User u = new User();
        u.setId("u1");
        u.setUsername("alice");
        u.setPasswordHash("hash");
        u.setEmail("a@x.com");
        u.setFullName("Alice");
        u.setUserType("LECTURER");
        u.setStatus(status);
        return u;
    }

    private void stubUser(String status) {
        User u = user(status);
        when(userRepository.findById("u1")).thenReturn(Optional.of(u));
        when(userRoleRepository.findRoleCodesByUserIdAndRoundId(any(), any())).thenReturn(List.of("ADMIN"));
        when(permissions.codes(any(), any())).thenReturn(Set.of("USER_READ"));
    }

    @Nested
    @DisplayName("JwtTokenProvider")
    class Provider {
        @Test
        @DisplayName("Token hợp lệ: sinh, xác thực và đọc userId")
        void validToken() {
            String token = provider.generateTokenByUserId("u1");
            when(revoked.existsById(anyString())).thenReturn(false);
            assertTrue(provider.validateToken(token));
            assertEquals("u1", provider.getUserIdFromToken(token));
        }

        @Test
        @DisplayName("Token đã bị thu hồi thì không hợp lệ")
        void revokedToken() {
            String token = provider.generateTokenByUserId("u1");
            when(revoked.existsById(anyString())).thenReturn(true);
            assertFalse(provider.validateToken(token));
        }

        @Test
        @DisplayName("Token hết hạn / giả mạo / rác bị từ chối")
        void invalidTokens() {
            String expired = Jwts.builder().subject("u1")
                    .expiration(new Date(System.currentTimeMillis() - 1000))
                    .signWith(Keys.hmacShaKeyFor(SECRET.getBytes())).compact();
            String forged = Jwts.builder().subject("u1")
                    .expiration(new Date(System.currentTimeMillis() + 60000))
                    .signWith(Keys.hmacShaKeyFor("another-secret-key-another-secret-key-0123456789".getBytes()))
                    .compact();
            String valid = provider.generateTokenByUserId("u1");
            String tampered = valid.substring(0, valid.length() - 3) + "abc";
            assertFalse(provider.validateToken(expired));
            assertFalse(provider.validateToken(forged));
            assertFalse(provider.validateToken(tampered));
            assertFalse(provider.validateToken("not-a-jwt"));
            assertThrows(Exception.class, () -> provider.getUserIdFromToken(expired));
        }

        @Test
        @DisplayName("Thu hồi token lưu hash và xóa token hết hạn")
        void revoke() {
            String token = provider.generateTokenByUserId("u1");
            provider.revokeToken(token);
            ArgumentCaptor<RevokedToken> cap = ArgumentCaptor.forClass(RevokedToken.class);
            verify(revoked).deleteByExpiresAtBefore(any());
            verify(revoked).save(cap.capture());
            assertEquals(64, cap.getValue().getTokenHash().length());
            assertNotNull(cap.getValue().getExpiresAt());
            assertThrows(Exception.class, () -> provider.revokeToken("bad"));
        }
    }

    @Nested
    @DisplayName("CustomUserDetails / Service")
    class Details {
        @Test
        @DisplayName("Tải theo userId gom role và permission")
        void loadByUserId() {
            stubUser("ACTIVE");
            CustomUserDetails d = detailsService.loadUserByUserId("u1", "r1");
            assertEquals("alice", d.getUsername());
            assertEquals("hash", d.getPassword());
            assertEquals(2, d.getAuthorities().size());
            assertTrue(d.getAuthorities().stream().map(GrantedAuthority::getAuthority)
                    .anyMatch("ROLE_ADMIN"::equals));
            assertTrue(d.isEnabled());
            assertTrue(d.isAccountNonLocked());
            assertTrue(d.isAccountNonExpired());
            assertTrue(d.isCredentialsNonExpired());
        }

        @Test
        @DisplayName("Tài khoản không ACTIVE bị khóa")
        void locked() {
            stubUser("LOCKED");
            CustomUserDetails d = detailsService.loadUserByUserId("u1", null);
            assertFalse(d.isEnabled());
            assertFalse(d.isAccountNonLocked());
        }

        @Test
        @DisplayName("Không tìm thấy user ném UsernameNotFoundException")
        void notFound() {
            when(userRepository.findById("x")).thenReturn(Optional.empty());
            when(userRepository.findByUsername("x")).thenReturn(Optional.empty());
            assertThrows(UsernameNotFoundException.class, () -> detailsService.loadUserByUserId("x", null));
            assertThrows(UsernameNotFoundException.class, () -> detailsService.loadUserByUsername("x"));
        }

        @Test
        @DisplayName("Tải theo username")
        void byUsername() {
            stubUser("ACTIVE");
            when(userRepository.findByUsername("alice")).thenReturn(Optional.of(user("ACTIVE")));
            assertEquals("alice", detailsService.loadUserByUsername("alice").getUsername());
        }
    }

    @Nested
    @DisplayName("JwtAuthenticationFilter")
    class FilterTests {
        private MockHttpServletRequest req(String uri, String auth) {
            MockHttpServletRequest r = new MockHttpServletRequest("GET", uri);
            r.setRequestURI(uri);
            if (auth != null) r.addHeader("Authorization", auth);
            return r;
        }

        @Test
        @DisplayName("Thiếu header: không xác thực nhưng vẫn đi tiếp")
        void missingHeader() throws Exception {
            MockHttpServletResponse res = new MockHttpServletResponse();
            MockHttpServletRequest r = req("/api/x", null);
            filter.doFilter(r, res, chain);
            assertNull(SecurityContextHolder.getContext().getAuthentication());
            verify(chain).doFilter(r, res);
        }

        @Test
        @DisplayName("Header sai scheme bị bỏ qua")
        void wrongScheme() throws Exception {
            MockHttpServletResponse res = new MockHttpServletResponse();
            filter.doFilter(req("/api/x", "Basic abc"), res, chain);
            assertNull(SecurityContextHolder.getContext().getAuthentication());
        }

        @Test
        @DisplayName("Token giả mạo: không set SecurityContext")
        void invalidToken() throws Exception {
            MockHttpServletResponse res = new MockHttpServletResponse();
            filter.doFilter(req("/api/x", "Bearer garbage"), res, chain);
            assertNull(SecurityContextHolder.getContext().getAuthentication());
            verify(chain).doFilter(any(), any());
        }

        @Test
        @DisplayName("Token hợp lệ: set SecurityContext với round header")
        void validToken() throws Exception {
            stubUser("ACTIVE");
            String token = provider.generateTokenByUserId("u1");
            MockHttpServletRequest r = req("/api/theses", "Bearer " + token);
            r.addHeader("X-Thesis-Round-Id", "round1");
            MockHttpServletResponse res = new MockHttpServletResponse();
            filter.doFilter(r, res, chain);
            assertNotNull(SecurityContextHolder.getContext().getAuthentication());
            assertEquals("alice", SecurityContextHolder.getContext().getAuthentication().getName());
            verify(userRoleRepository).findRoleCodesByUserIdAndRoundId("u1", "round1");
            verify(chain).doFilter(r, res);
        }

        @Test
        @DisplayName("Endpoint cấu hình bỏ qua round id (kể cả /api/menus nhưng không /my-menus)")
        void configEndpointsIgnoreRound() throws Exception {
            stubUser("ACTIVE");
            String token = provider.generateTokenByUserId("u1");
            for (String uri : List.of("/api/rbac/x", "/api/users", "/api/roles", "/api/permissions", "/api/menus")) {
                MockHttpServletRequest r = req(uri, "Bearer " + token);
                r.addHeader("X-Thesis-Round-Id", "round1");
                filter.doFilter(r, new MockHttpServletResponse(), chain);
                SecurityContextHolder.clearContext();
            }
            verify(userRoleRepository, times(5)).findRoleCodesByUserIdAndRoundId("u1", null);

            MockHttpServletRequest r = req("/api/menus/my-menus", "Bearer " + token);
            r.addHeader("X-Thesis-Round-Id", "round1");
            filter.doFilter(r, new MockHttpServletResponse(), chain);
            verify(userRoleRepository).findRoleCodesByUserIdAndRoundId("u1", "round1");
        }

        @Test
        @DisplayName("Tài khoản bị khóa: 401 và dừng chuỗi filter")
        void lockedAccount() throws Exception {
            stubUser("LOCKED");
            String token = provider.generateTokenByUserId("u1");
            MockHttpServletResponse res = new MockHttpServletResponse();
            filter.doFilter(req("/api/x", "Bearer " + token), res, chain);
            assertEquals(401, res.getStatus());
            assertNull(SecurityContextHolder.getContext().getAuthentication());
            verify(chain, never()).doFilter(any(), any());
        }

        @Test
        @DisplayName("User đã xóa khỏi DB: không xác thực, chuỗi vẫn tiếp tục")
        void userMissing() throws Exception {
            when(userRepository.findById("u1")).thenReturn(Optional.empty());
            String token = provider.generateTokenByUserId("u1");
            filter.doFilter(req("/api/x", "Bearer " + token), new MockHttpServletResponse(), chain);
            assertNull(SecurityContextHolder.getContext().getAuthentication());
            verify(chain).doFilter(any(), any());
        }
    }
}
