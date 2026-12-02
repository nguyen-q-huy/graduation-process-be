package com.example.graduationprocessbe.service;

import com.example.graduationprocessbe.dto.ApiResponseWrapper;
import com.example.graduationprocessbe.dto.response.PageResponse;
import com.example.graduationprocessbe.dto.response.ThesisResponse;
import com.example.graduationprocessbe.entity.Thesis;
import com.example.graduationprocessbe.entity.User;
import com.example.graduationprocessbe.repository.UserRepository;
import com.example.graduationprocessbe.security.CustomUserDetails;
import com.example.graduationprocessbe.util.ApiResponses;
import com.example.graduationprocessbe.util.PageUtil;
import com.example.graduationprocessbe.util.PaginationUtils;
import org.flowable.engine.HistoryService;
import org.flowable.engine.TaskService;
import org.flowable.engine.history.HistoricProcessInstance;
import org.flowable.task.api.Task;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Answers;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("Các service/tiện ích nhỏ: người dùng hiện tại, phân quyền, nhãn quy trình, phân trang")
class SmallServicesAndUtilsTest {

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    private static CustomUserDetails details(String id) {
        return new CustomUserDetails(id, "u", "p", "Name", "e@x", "STUDENT", "ACTIVE", List.of(), Set.of(), List.of());
    }

    @Nested
    @DisplayName("CurrentUserService")
    class CurrentUser {
        @Mock UserRepository repo;

        @Test
        @DisplayName("Không có xác thực -> rỗng")
        void noAuth() {
            assertTrue(new CurrentUserService(repo).getCurrentUser().isEmpty());
        }

        @Test
        @DisplayName("Chưa authenticated hoặc principal không phải CustomUserDetails -> rỗng")
        void notAuthenticatedOrWrongPrincipal() {
            var unauth = new UsernamePasswordAuthenticationToken(details("1"), null);
            unauth.setAuthenticated(false);
            SecurityContextHolder.getContext().setAuthentication(unauth);
            assertTrue(new CurrentUserService(repo).getCurrentUser().isEmpty());

            var auth = new TestingAuthenticationToken("someone", "x");
            auth.setAuthenticated(true);
            SecurityContextHolder.getContext().setAuthentication(auth);
            assertTrue(new CurrentUserService(repo).getCurrentUser().isEmpty());
            verifyNoInteractions(repo);
        }

        @Test
        @DisplayName("Principal hợp lệ -> tra repository theo userId")
        void found() {
            User u = new User();
            u.setId("u1");
            when(repo.findById("u1")).thenReturn(Optional.of(u));
            SecurityContextHolder.getContext().setAuthentication(
                    new UsernamePasswordAuthenticationToken(details("u1"), null, List.of()));
            assertSame(u, new CurrentUserService(repo).getCurrentUser().orElseThrow());
        }
    }

    @Nested
    @DisplayName("PermissionGuard")
    class Guard {
        @Mock CurrentUserService current;
        @Mock EffectivePermissionService perms;

        @Test
        @DisplayName("Có quyền / không có quyền / không có user")
        void allowedAndRequire() {
            User u = new User();
            u.setId("u1");
            when(current.getCurrentUser()).thenReturn(Optional.of(u));
            when(perms.codes("u1", "r1")).thenReturn(Set.of("A"));
            var guard = new PermissionGuard(current, perms);
            assertTrue(guard.allowed("A", "r1"));
            assertFalse(guard.allowed("B", "r1"));
            assertDoesNotThrow(() -> guard.require("A", "r1"));
            assertThrows(AccessDeniedException.class, () -> guard.require("B", "r1"));

            when(current.getCurrentUser()).thenReturn(Optional.empty());
            assertFalse(guard.allowed("A", "r1"));
        }
    }

    @Nested
    @DisplayName("WorkflowPresentationService")
    class Presentation {
        @Mock(answer = Answers.RETURNS_DEEP_STUBS) HistoryService history;
        @Mock(answer = Answers.RETURNS_DEEP_STUBS) TaskService tasks;
        @Mock JdbcTemplate jdbc;

        @Test
        @DisplayName("Các trạng thái cố định")
        void fixedStatuses() {
            var s = new WorkflowPresentationService(history, tasks, jdbc);
            assertEquals("Chưa bắt đầu", s.statusLabel("p", null));
            assertEquals("Chưa bắt đầu", s.statusLabel("p", " "));
            assertEquals("Đã hoàn thành", s.statusLabel("p", "COMPLETED"));
            assertEquals("Chờ giảng viên xác nhận", s.statusLabel("p", "PENDING_SUPERVISOR"));
            assertEquals("Chờ giảng viên xác nhận", s.statusLabel("p", "REGISTERED"));
            assertEquals("Giảng viên từ chối hướng dẫn", s.statusLabel("p", "GUIDANCE_REJECTED"));
            assertEquals("Giảng viên xác nhận hướng dẫn", s.statusLabel("p", "confirmGuidance"));
        }

        @Test
        @DisplayName("Nhãn lấy từ workflow_steps, rỗng thì lấy tên task active, không có thì mặc định")
        void dynamicLabels() {
            var s = new WorkflowPresentationService(history, tasks, jdbc);
            assertNull(s.stepLabel(null, "x"));
            assertNull(s.stepLabel("p", null));
            assertEquals("Đang xử lý hồ sơ", s.statusLabel(null, "stepX"));

            when(history.createHistoricProcessInstanceQuery().processInstanceId("p").singleResult()).thenReturn(null);
            assertNull(s.stepLabel("p", "stepX"));

            HistoricProcessInstance hpi = mock(HistoricProcessInstance.class);
            when(hpi.getProcessDefinitionId()).thenReturn("def");
            when(history.createHistoricProcessInstanceQuery().processInstanceId("q").singleResult()).thenReturn(hpi);
            when(jdbc.queryForList(anyString(), eq(String.class), any(Object[].class))).thenReturn(List.of("Nộp đề cương"));
            assertEquals("Nộp đề cương", s.statusLabel("q", "submit"));

            when(jdbc.queryForList(anyString(), eq(String.class), any(Object[].class))).thenReturn(List.of());
            assertNull(s.stepLabel("q", "submit"));
            Task other = mock(Task.class);
            when(other.getTaskDefinitionKey()).thenReturn("zzz");
            Task match = mock(Task.class);
            when(match.getTaskDefinitionKey()).thenReturn("submit");
            when(match.getName()).thenReturn("Tên task");
            org.flowable.task.api.TaskQuery tq = mock(org.flowable.task.api.TaskQuery.class, Answers.RETURNS_SELF);
            when(tasks.createTaskQuery()).thenReturn(tq);
            when(tq.list()).thenReturn(List.of(other, match));
            assertEquals("Tên task", s.statusLabel("q", "submit"));
            when(tq.list()).thenReturn(List.of(other));
            assertEquals("Đang xử lý hồ sơ", s.statusLabel("q", "submit"));
        }

        @Test
        @DisplayName("describe gán currentStatusLabel")
        void describe() {
            var s = new WorkflowPresentationService(history, tasks, jdbc);
            Thesis t = new Thesis();
            t.setCurrentStatus("COMPLETED");
            ThesisResponse r = new ThesisResponse();
            assertSame(r, s.describe(t, r));
            assertEquals("Đã hoàn thành", r.getCurrentStatusLabel());
        }
    }

    @Nested
    @DisplayName("CalendarDateRange")
    class Calendar {
        @Test
        @DisplayName("Thiếu ngày học kỳ -> lỗi; null thời gian -> lỗi")
        void nulls() {
            var a = OffsetDateTime.parse("2026-09-02T00:00:00+07:00");
            var b = OffsetDateTime.parse("2026-09-03T00:00:00+07:00");
            assertThrows(IllegalArgumentException.class, () -> CalendarDateRange.validate(a, b, null, LocalDate.parse("2026-12-31"), "m"));
            assertThrows(IllegalArgumentException.class, () -> CalendarDateRange.validate(a, b, LocalDate.parse("2026-09-01"), null, "m"));
            assertThrows(IllegalArgumentException.class, () -> CalendarDateRange.validate(null, b, LocalDate.parse("2026-09-01"), LocalDate.parse("2026-12-31"), "m"));
            assertThrows(IllegalArgumentException.class, () -> CalendarDateRange.validate(a, null, LocalDate.parse("2026-09-01"), LocalDate.parse("2026-12-31"), "m"));
        }
    }

    @Nested
    @DisplayName("util")
    class Utils {
        @Test
        @DisplayName("ApiResponses.ok bọc dữ liệu với HTTP 200")
        void ok() {
            var res = ApiResponses.ok("data");
            assertEquals(HttpStatus.OK, res.getStatusCode());
            ApiResponseWrapper<String> body = res.getBody();
            assertEquals("data", body.getData());
            assertEquals("SUCCESS", body.getStatus());
        }

        @Test
        @DisplayName("PageUtil.of: chuẩn hoá page/size/sort")
        void pageUtil() {
            Pageable p = PageUtil.of(0, 500, "name", "asc", Set.of("name"), "createdDate");
            assertEquals(0, p.getPageNumber());
            assertEquals(100, p.getPageSize());
            assertEquals(Sort.Direction.ASC, p.getSort().getOrderFor("name").getDirection());
            assertNotNull(p.getSort().getOrderFor("id"));

            Pageable q = PageUtil.of(3, 0, "evil", "xyz", Set.of("name"), "id");
            assertEquals(2, q.getPageNumber());
            assertEquals(1, q.getPageSize());
            assertEquals(Sort.Direction.DESC, q.getSort().getOrderFor("id").getDirection());
            assertNull(q.getSort().getOrderFor("evil"));

            Pageable r = PageUtil.of(1, 10, null, null, Set.of(), "createdDate");
            assertNotNull(r.getSort().getOrderFor("createdDate"));
        }

        @Test
        @DisplayName("PageUtil.likePattern escape ký tự đặc biệt")
        void like() {
            assertEquals("%a\\%b\\_c\\\\d%", PageUtil.likePattern("  A%B_C\\D "));
        }

        @Test
        @DisplayName("PaginationUtils.page: mặc định, trang giữa, vượt trang, null")
        void pagination() {
            List<Integer> src = new ArrayList<>();
            for (int i = 1; i <= 45; i++) src.add(i);
            PageResponse<Integer> d = PaginationUtils.page(src, null, null);
            assertEquals(20, d.getSize());
            assertEquals(1, d.getPage());
            assertEquals(3, d.getTotalPages());
            assertTrue(d.isFirst());
            assertFalse(d.isLast());
            PageResponse<Integer> mid = PaginationUtils.page(src, 2, 20);
            assertEquals(21, mid.getContent().get(0));
            assertFalse(mid.isFirst());
            assertFalse(mid.isLast());
            PageResponse<Integer> past = PaginationUtils.page(src, 9, 0);
            assertTrue(past.getContent().isEmpty());
            assertTrue(past.isLast());
            PageResponse<Integer> nul = PaginationUtils.page(null, 0, -1);
            assertEquals(0, nul.getTotalElements());
            assertEquals(0, nul.getTotalPages());
            assertTrue(nul.isLast());
        }

        @Test
        @DisplayName("PaginationUtils.normalize")
        void normalize() {
            assertEquals("", PaginationUtils.normalize(null));
            assertEquals("abc", PaginationUtils.normalize("  AbC "));
        }
    }
}
