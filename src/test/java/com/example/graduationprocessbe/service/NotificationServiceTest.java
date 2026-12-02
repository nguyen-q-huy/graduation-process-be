package com.example.graduationprocessbe.service;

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
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("NotificationService")
class NotificationServiceTest {
    @Mock JdbcTemplate jdbc;
    @Mock WorkflowMailService mail;
    @Mock ApplicationEventPublisher events;
    @Mock PlatformTransactionManager txManager;
    @Mock NamedParameterJdbcTemplate named;

    NotificationService service;

    @BeforeEach
    void setUp() {
        service = new NotificationService(jdbc, mail, events, txManager);
        ReflectionTestUtils.setField(service, "named", named);
        when(mail.absolute(any())).thenAnswer(i -> i.getArgument(0));
        when(mail.isEnabled()).thenReturn(true);
        when(jdbc.queryForObject(contains("EXISTS(SELECT 1 FROM thesis_rounds"), eq(Boolean.class), any(Object[].class))).thenReturn(false);
        when(jdbc.update(contains("INSERT INTO notifications"), any(Object[].class))).thenReturn(1);
    }

    Map<String, Object> user(String id, String username, String fullName, String email) {
        var m = new HashMap<String, Object>();
        m.put("id", id);
        m.put("username", username);
        m.put("full_name", fullName);
        m.put("email", email);
        return m;
    }

    void activeUsers(Map<String, Object>... users) {
        List<Map<String, Object>> list = List.of(users);
        when(named.queryForList(contains("FROM users"), anyMap())).thenReturn(list);
    }

    NotificationService.Notice notice(String subject, String body, String priority, String cc, String bcc, Collection<String> ids) {
        return new NotificationService.Notice("T", "DEADLINE", "r", "s", "EV", ids, Map.of("tenDot", "Đợt"), "/x",
                subject, body, priority, cc, bcc);
    }

    @Nested
    @DisplayName("publish / onPublished")
    class Publish {
        @Test
        @DisplayName("Given danh sách người nhận rỗng When publish Then không phát sự kiện")
        void emptyAudience() {
            service.publish(notice("s", "b", null, null, null, null));
            service.publish(notice("s", "b", null, null, null, List.of()));
            verifyNoInteractions(events);
        }

        @Test
        @DisplayName("Given có người nhận When publish Then phát sự kiện Published")
        void publishes() {
            service.publish(notice("s", "b", null, null, null, List.of("u")));
            verify(events).publishEvent(any(NotificationService.Published.class));
        }

        @Test
        @DisplayName("Given sự kiện hợp lệ When onPublished Then giao thông báo trong giao dịch riêng")
        void delivers() {
            activeUsers();
            service.onPublished(new NotificationService.Published(notice("s", "b", null, null, null, List.of("u"))));
            verify(named).queryForList(contains("FROM users"), anyMap());
        }

        @Test
        @DisplayName("Given thiếu mẫu thông báo When onPublished Then lỗi được nuốt và ghi log")
        void failureSwallowed() {
            var n = notice(null, null, null, null, null, List.of("u"));
            assertDoesNotThrow(() -> service.onPublished(new NotificationService.Published(n)));
        }

        @Test
        @DisplayName("Given Notice.of When tạo Then các trường nội dung để trống")
        void noticeOf() {
            var n = NotificationService.Notice.of("T", "C", "r", "s", "e", List.of("u"), Map.of(), "/l");
            assertNull(n.subject());
            assertEquals("T", n.templateCode());
        }
    }

    @Nested
    @DisplayName("stepEmailEnabled")
    class StepEmail {
        @Test
        @DisplayName("Given chiến dịch hoặc thiếu round/step When kiểm tra Then luôn bật")
        void alwaysOn() {
            assertTrue(service.stepEmailEnabled(new NotificationService.Notice("T", "CAMPAIGN", "r", "s", "e", null, null, null, null, null, null, null, null)));
            assertTrue(service.stepEmailEnabled(new NotificationService.Notice("T", "X", null, "s", "e", null, null, null, null, null, null, null, null)));
            assertTrue(service.stepEmailEnabled(new NotificationService.Notice("T", "X", "r", null, "e", null, null, null, null, null, null, null, null)));
        }

        @Test
        @DisplayName("Given bước tắt email When kiểm tra Then trả false")
        void disabledStep() {
            when(jdbc.queryForObject(contains("EXISTS(SELECT 1 FROM thesis_rounds"), eq(Boolean.class), any(Object[].class))).thenReturn(true);
            assertFalse(service.stepEmailEnabled(notice(null, null, null, null, null, null)));
        }
    }

    @Nested
    @DisplayName("deliver")
    class Deliver {
        @Test
        @DisplayName("Given mẫu không tồn tại When giao Then báo lỗi")
        void missingTemplate() {
            assertThrows(IllegalStateException.class, () -> service.deliver(notice(null, "b", null, null, null, List.of("u"))));
        }

        @Test
        @DisplayName("Given mẫu có ưu tiên hợp lệ và nhiều người nhận When giao Then lưu hộp thư, xếp mail và gửi một bản sao CC/BCC")
        void multipleRecipients() {
            Map<String, Object> template = Map.of("subject", "Chào {{tenNguoiNhan}}", "body", "<p>{{maSinhVien}}</p>", "priority", "HIGH");
            List<Map<String, Object>> rows = List.of(template);
            when(jdbc.queryForList(contains("FROM notification_templates"), any(Object[].class))).thenReturn(rows);
            activeUsers(user("1", "sv1", "Nguyễn A", "a@x.vn"), user("2", "sv2", " ", "b@x.vn"),
                    user("3", "sv3", null, null), user("4", "sv4", "D", "d@x.vn"));
            when(jdbc.update(contains("INSERT INTO notifications"), any(Object[].class))).thenReturn(1, 1, 1, 0);
            int created = service.deliver(notice(null, null, null, "c@x.vn, ,d@x.vn", "e@x.vn", List.of("1", "2", "3", "4", "1")));
            assertEquals(3, created);
            ArgumentCaptor<WorkflowMailService.Mail> mails = ArgumentCaptor.forClass(WorkflowMailService.Mail.class);
            verify(mail, times(2 + 3)).enqueue(mails.capture());
            var copies = mails.getAllValues().stream().filter(m -> m.eventKey().endsWith(":COPY")).toList();
            assertEquals(3, copies.size());
            assertTrue(copies.getFirst().subject().startsWith("[Bản sao] "));
            assertEquals("HIGH", mails.getAllValues().getFirst().priority());
            assertNull(mails.getAllValues().getFirst().cc());
        }

        @Test
        @DisplayName("Given một người nhận When giao Then CC/BCC gắn vào chính email đó")
        void singleRecipient() {
            activeUsers(user("1", "sv1", "A", "a@x.vn"));
            int created = service.deliver(notice("S", "B", "BAD", "c@x.vn", "d@x.vn", List.of("1")));
            assertEquals(1, created);
            ArgumentCaptor<WorkflowMailService.Mail> mails = ArgumentCaptor.forClass(WorkflowMailService.Mail.class);
            verify(mail).enqueue(mails.capture());
            assertEquals("c@x.vn", mails.getValue().cc());
            assertEquals("NORMAL", mails.getValue().priority());
        }

        @Test
        @DisplayName("Given ưu tiên LOW hoặc mail tắt When giao Then chỉ có thông báo trong hệ thống")
        void noMail() {
            activeUsers(user("1", "sv1", "A", "a@x.vn"));
            assertEquals(1, service.deliver(notice("S", "B", "LOW", null, null, List.of("1"))));
            when(mail.isEnabled()).thenReturn(false);
            assertEquals(1, service.deliver(notice("S", "B", null, null, null, List.of("1"))));
            verify(mail, never()).enqueue(any());
        }

        @Test
        @DisplayName("Given nhiều người nhận nhưng không ai mới When giao Then không gửi bản sao")
        void noneCreated() {
            activeUsers(user("1", "a", "A", "a@x.vn"), user("2", "b", "B", "b@x.vn"));
            when(jdbc.update(contains("INSERT INTO notifications"), any(Object[].class))).thenReturn(0);
            assertEquals(0, service.deliver(notice("S", "B", null, "c@x.vn", null, List.of("1", "2"))));
            verify(mail, never()).enqueue(any());
        }

        @Test
        @DisplayName("Given hơn 1000 người nhận When giao Then truy vấn người dùng theo từng lô")
        void batches() {
            activeUsers();
            var ids = new ArrayList<String>();
            for (int i = 0; i < 1001; i++) ids.add("u" + i);
            service.deliver(notice("S", "B", null, null, null, ids));
            verify(named, times(2)).queryForList(contains("FROM users"), anyMap());
        }
    }

    @Nested
    @DisplayName("roundAudience / audienceSummary")
    class Audience {
        @Test
        @DisplayName("Given từng loại đối tượng When lấy danh sách Then dùng đúng truy vấn")
        void audiences() {
            when(named.queryForList(anyString(), anyMap(), eq(String.class))).thenReturn(List.of("u"));
            for (String a : new String[]{"STUDENT", "LECTURER", "FACULTY_STAFF", "COMMITTEE", "ALL", null, "OTHER"})
                assertEquals(List.of("u"), service.roundAudience("r", a));
            ArgumentCaptor<String> sql = ArgumentCaptor.forClass(String.class);
            verify(named, times(7)).queryForList(sql.capture(), anyMap(), eq(String.class));
            assertTrue(sql.getAllValues().get(0).contains("round_notification_students"));
            assertTrue(sql.getAllValues().get(1).contains("round_lecturers"));
            assertTrue(sql.getAllValues().get(2).contains("user_roles"));
            assertTrue(sql.getAllValues().get(4).contains("UNION"));
        }

        @Test
        @DisplayName("Given đối tượng lạ When tóm tắt Then báo lỗi")
        void invalid() {
            assertThrows(IllegalArgumentException.class, () -> service.audienceSummary("r", "NOPE"));
        }

        @Test
        @DisplayName("Given người nhận có/không có email When tóm tắt Then đếm đúng")
        void summary() {
            when(named.queryForList(anyString(), anyMap(), eq(String.class))).thenReturn(List.of("1", "2", "3"));
            activeUsers(user("1", "a", "A", "a@x.vn"), user("2", "b", "B", " "), user("3", "c", "C", null));
            var result = service.audienceSummary("r", null);
            assertEquals(3, result.get("recipientCount"));
            assertEquals(1L, result.get("emailCount"));
            assertEquals(2L, result.get("missingEmailCount"));
            assertNotNull(service.audienceSummary("r", "LECTURER"));
        }
    }

    @Nested
    @DisplayName("render / validate")
    class Rendering {
        @Test
        @DisplayName("Given biến lạ và template null When render Then biến lạ thành rỗng")
        void render() {
            assertEquals("", NotificationService.render(null, Map.of()));
            assertEquals("Hi  Đợt!", NotificationService.render("Hi {{ x }} {{tenDot}}!", Map.of("tenDot", "Đợt")));
        }

        @Test
        @DisplayName("Given văn bản thường When renderBody Then không escape")
        void renderBodyPlain() {
            assertEquals("a <b", NotificationService.renderBody("{{tenDot}}", Map.of("tenDot", "a <b")));
        }

        @Test
        @DisplayName("Given biến không hỗ trợ When validate Then báo lỗi; null thì bỏ qua")
        void validate() {
            assertDoesNotThrow(() -> NotificationService.validate(null, "X"));
            assertDoesNotThrow(() -> NotificationService.validate("{{tenDot}}", "X"));
            assertThrows(IllegalArgumentException.class, () -> NotificationService.validate("{{nope}}", "X"));
            assertEquals(NotificationService.VARIABLES, NotificationService.sampleVars().keySet());
        }
    }
}
