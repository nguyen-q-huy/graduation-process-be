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
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import java.time.OffsetDateTime;
import java.util.*;

import static com.example.graduationprocessbe.service.RoundMailManagementService.CampaignRequest;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("RoundMailManagementService")
class RoundMailManagementServiceTest {
    @Mock JdbcTemplate jdbc;
    @Mock NotificationService notifications;
    @Mock WorkflowMailService mail;

    RoundMailManagementService service;
    final OffsetDateTime future = OffsetDateTime.now().plusDays(1);

    @BeforeEach
    void setUp() {
        service = new RoundMailManagementService(jdbc, notifications, mail);
        when(jdbc.queryForObject(contains("SELECT count(*) FROM thesis_rounds"), eq(Integer.class), any(Object[].class))).thenReturn(1);
        when(jdbc.queryForObject(contains("SELECT name FROM thesis_rounds"), eq(String.class), any(Object[].class))).thenReturn("Đợt 1");
        when(jdbc.queryForObject(contains("FROM round_step_windows WHERE"), eq(Integer.class), any(Object[].class))).thenReturn(1);
        when(mail.absolute(any())).thenAnswer(i -> i.getArgument(0));
        when(mail.render(any(), any(), any())).thenReturn("<html/>");
        when(notifications.audienceSummary(any(), any())).thenReturn(Map.of("recipientCount", 2));
        when(notifications.roundAudience(any(), any())).thenReturn(List.of("u1"));
    }

    CampaignRequest request(String subject, String message, OffsetDateTime at, String audience, String step,
                            String priority, String cc, String mode, String draftId) {
        return new CampaignRequest(subject, message, at, audience, step, priority, cc, null, mode, draftId);
    }

    CampaignRequest valid(String mode) {
        return request(" Tiêu đề ", " Nội dung ", future, null, null, null, null, mode, null);
    }

    @Nested
    @DisplayName("Đợt, sinh viên nhận và nhắc hạn")
    class Basics {
        @Test
        @DisplayName("Given đợt không tồn tại (0 hoặc null) When thao tác Then báo lỗi")
        void missingRound() {
            when(jdbc.queryForObject(contains("SELECT count(*) FROM thesis_rounds"), eq(Integer.class), any(Object[].class))).thenReturn(0);
            assertThrows(IllegalArgumentException.class, () -> service.recipientStudents("r"));
            when(jdbc.queryForObject(contains("SELECT count(*) FROM thesis_rounds"), eq(Integer.class), any(Object[].class))).thenReturn(null);
            assertThrows(IllegalArgumentException.class, () -> service.settings("r"));
        }

        @Test
        @DisplayName("Given đợt hợp lệ When xem danh sách SV, cấu hình, chiến dịch, lịch sử Then truy vấn dữ liệu")
        void queries() {
            service.recipientStudents("r");
            service.settings("r");
            service.campaigns("r");
            service.deliveries("r");
            verify(jdbc).queryForList(contains("FROM users u WHERE u.user_type='STUDENT'"), any(Object[].class));
            verify(jdbc).queryForMap(contains("round_mail_settings"), any(Object[].class));
            verify(jdbc).queryForList(contains("FROM round_mail_campaigns c"), any(Object[].class));
            verify(jdbc).queryForList(contains("FROM workflow_mail_outbox WHERE round_id=?"), any(Object[].class));
        }

        @Test
        @DisplayName("Given danh sách SV null hoặc chứa null When lưu Then báo lỗi")
        void invalidStudents() {
            assertThrows(IllegalArgumentException.class, () -> service.saveRecipientStudents("r", null));
            assertThrows(IllegalArgumentException.class, () -> service.saveRecipientStudents("r", Arrays.asList("a", null)));
        }

        @Test
        @DisplayName("Given số giờ nhắc sai When lưu nhắc hạn theo mốc Then báo lỗi")
        void invalidReminder() {
            for (var input : List.of(new RoundMailManagementService.ReminderInput(-1, 0, 0),
                    new RoundMailManagementService.ReminderInput(721, 0, 0),
                    new RoundMailManagementService.ReminderInput(0, -1, 0),
                    new RoundMailManagementService.ReminderInput(0, 721, 0),
                    new RoundMailManagementService.ReminderInput(0, 0, -1),
                    new RoundMailManagementService.ReminderInput(0, 0, 721)))
                assertThrows(IllegalArgumentException.class, () -> service.saveReminder("r", "s", input));
            assertThrows(IllegalArgumentException.class, () -> service.saveReminder("r", "s", null));
        }

        @Test
        @DisplayName("Given mốc tồn tại hoặc không When lưu nhắc hạn Then cập nhật hoặc báo lỗi")
        void reminder() {
            var input = new RoundMailManagementService.ReminderInput(1, 2, 3);
            assertThrows(IllegalArgumentException.class, () -> service.saveReminder("r", "s", input));
            when(jdbc.update(contains("UPDATE round_step_windows"), any(Object[].class))).thenReturn(1);
            assertDoesNotThrow(() -> service.saveReminder("r", "s", input));
        }

        @Test
        @DisplayName("Given cấu hình giờ nhắc When lưu Then kiểm tra khoảng 0-720, lưu và xoá hàng đợi chưa gửi")
        void saveSettings() {
            assertThrows(IllegalArgumentException.class, () -> service.saveSettings("r", -1, 0));
            assertThrows(IllegalArgumentException.class, () -> service.saveSettings("r", 721, 0));
            assertThrows(IllegalArgumentException.class, () -> service.saveSettings("r", 0, -1));
            assertThrows(IllegalArgumentException.class, () -> service.saveSettings("r", 0, 721));
            service.saveSettings("r", 48, 24);
            verify(jdbc).update(contains("INSERT INTO round_mail_settings"), eq("r"), eq(48), eq(24));
            verify(jdbc).update(contains("DELETE FROM workflow_mail_outbox"), eq("r"));
        }
    }

    @Nested
    @DisplayName("preview")
    class Preview {
        @Test
        @DisplayName("Given nội dung thiếu/sai When xem trước Then báo lỗi")
        void invalid() {
            assertThrows(IllegalArgumentException.class, () -> service.preview("r", null));
            assertThrows(IllegalArgumentException.class, () -> service.preview("r", request(null, "m", null, null, null, null, null, null, null)));
            assertThrows(IllegalArgumentException.class, () -> service.preview("r", request(" ", "m", null, null, null, null, null, null, null)));
            assertThrows(IllegalArgumentException.class, () -> service.preview("r", request("x".repeat(256), "m", null, null, null, null, null, null, null)));
            assertThrows(IllegalArgumentException.class, () -> service.preview("r", request("s", null, null, null, null, null, null, null, null)));
            assertThrows(IllegalArgumentException.class, () -> service.preview("r", request("s", " ", null, null, null, null, null, null, null)));
            assertThrows(IllegalArgumentException.class, () -> service.preview("r", request("{{bad}}", "m", null, null, null, null, null, null, null)));
        }

        @Test
        @DisplayName("Given không có mốc When xem trước Then render biến đợt và tóm tắt người nhận")
        void withoutStep() {
            var result = service.preview("r", request("Đợt {{tenDot}}", "Chào {{tenNguoiNhan}}", null, "STUDENT", null, null, null, null, null));
            assertEquals("Đợt Đợt 1", result.get("subject"));
            assertEquals("<html/>", result.get("html"));
            assertEquals(2, result.get("recipientCount"));
            assertEquals(false, result.get("mailEnabled"));
        }

        @Test
        @DisplayName("Given mốc đã cấu hình When xem trước Then thêm biến tên mốc và thời gian")
        void withStep() {
            Map<String, Object> slot = Map.of("opens_at", Timestamp.from(OffsetDateTime.parse("2026-01-01T00:00:00Z").toInstant()),
                    "closes_at", OffsetDateTime.parse("2026-01-02T00:00:00Z"), "label", "Nộp");
            List<Map<String, Object>> slots = List.of(slot);
            when(jdbc.queryForList(contains("FROM round_step_windows w"), any(Object[].class))).thenReturn(slots);
            var result = service.preview("r", request("{{tenMoc}}", "{{batDau}} - {{hanChot}}", null, null, "s", null, null, null, null));
            assertEquals("Nộp", result.get("subject"));
            verify(mail).render(eq("Nộp"), eq("01/01/2026 07:00 - 02/01/2026 07:00"), eq("/dashboard"));
        }

        @Test
        @DisplayName("Given mốc chưa cấu hình When xem trước Then báo lỗi")
        void stepMissing() {
            assertThrows(IllegalArgumentException.class,
                    () -> service.preview("r", request("s", "m", null, null, "s", null, null, null, null)));
        }
    }

    @Nested
    @DisplayName("schedule")
    class Schedule {
        @Test
        @DisplayName("Given tham số sai When lên lịch Then báo lỗi")
        void invalid() {
            assertThrows(IllegalArgumentException.class, () -> service.schedule("r", request("s", "m", future, null, null, null, null, "BAD", null), "u"));
            assertThrows(IllegalArgumentException.class, () -> service.schedule("r", request("s", "m", null, null, null, null, null, null, null), "u"));
            assertThrows(IllegalArgumentException.class, () -> service.schedule("r", request("s", "m", OffsetDateTime.now().minusDays(1), null, null, null, null, "SCHEDULED", null), "u"));
            assertThrows(IllegalArgumentException.class, () -> service.schedule("r", request("s", "m", future, "NOPE", null, null, null, null, null), "u"));
            assertThrows(IllegalArgumentException.class, () -> service.schedule("r", request("s", "m", future, "ALL", null, "URGENT", null, null, null), "u"));
            assertThrows(IllegalArgumentException.class, () -> service.schedule("r", request("s", "m", future, "ALL", null, "HIGH", "bad-address", null, null), "u"));
        }

        @Test
        @DisplayName("Given mốc chưa có thời gian trong đợt When lên lịch Then báo lỗi")
        void stepNotConfigured() {
            when(jdbc.queryForObject(contains("FROM round_step_windows WHERE"), eq(Integer.class), any(Object[].class))).thenReturn(0);
            assertThrows(IllegalArgumentException.class, () -> service.schedule("r", request("s", "m", future, null, "step", null, null, null, null), "u"));
            when(jdbc.queryForObject(contains("FROM round_step_windows WHERE"), eq(Integer.class), any(Object[].class))).thenReturn(null);
            assertThrows(IllegalArgumentException.class, () -> service.schedule("r", request("s", "m", future, null, "step", null, null, null, null), "u"));
        }

        @Test
        @DisplayName("Given lịch gửi tương lai When lên lịch Then chèn chiến dịch SCHEDULED với giá trị mặc định")
        void scheduled() {
            String id = service.schedule("r", valid(null), "u");
            assertNotNull(id);
            ArgumentCaptor<Object[]> args = ArgumentCaptor.forClass(Object[].class);
            verify(jdbc).update(contains("INSERT INTO round_mail_campaigns"), args.capture());
            List<Object> v = Arrays.asList(args.getValue());
            assertTrue(v.contains("STUDENT"));
            assertTrue(v.contains("NORMAL"));
            assertTrue(v.contains("SCHEDULED"));
            assertTrue(v.contains("Tiêu đề"));
        }

        @Test
        @DisplayName("Given chế độ DRAFT với mốc và CC When lưu Then trạng thái DRAFT")
        void draft() {
            var req = request("s", "m", null, "LECTURER", "step", "LOW", "A@x.vn", "DRAFT", null);
            service.schedule("r", req, "u");
            ArgumentCaptor<Object[]> args = ArgumentCaptor.forClass(Object[].class);
            verify(jdbc).update(contains("INSERT INTO round_mail_campaigns"), args.capture());
            List<Object> v = Arrays.asList(args.getValue());
            assertTrue(v.contains("DRAFT"));
            assertTrue(v.contains("a@x.vn"));
        }

        @Test
        @DisplayName("Given bản nháp có sẵn When lưu lại Then cập nhật; nếu không còn là nháp thì báo lỗi")
        void updateDraft() {
            var req = request("s", "m", future, null, null, null, null, "SCHEDULED", "draft1");
            assertThrows(IllegalArgumentException.class, () -> service.schedule("r", req, "u"));
            when(jdbc.update(contains("UPDATE round_mail_campaigns SET subject=?"), any(Object[].class))).thenReturn(1);
            assertEquals("draft1", service.schedule("r", req, "u"));
        }

        @Test
        @DisplayName("Given chế độ NOW When lên lịch Then gửi ngay và đánh dấu QUEUED")
        void sendNow() {
            when(notifications.deliver(any())).thenReturn(3);
            String id = service.schedule("r", request("s", "m", null, "ALL", null, null, null, "NOW", null), "u");
            verify(jdbc).update(contains("status='QUEUED'"), eq(3), eq(id));
        }

        @Test
        @DisplayName("Given không có người nhận When gửi ngay Then báo lỗi")
        void sendNowNoRecipients() {
            when(notifications.deliver(any())).thenReturn(0);
            assertThrows(IllegalArgumentException.class, () -> service.schedule("r", request("s", "m", null, null, "step", null, null, "NOW", null), "u"));
        }
    }

    @Nested
    @DisplayName("cancel / queueScheduled")
    class Queue {
        @Test
        @DisplayName("Given chiến dịch đang chờ When huỷ Then thành công; ngược lại báo lỗi")
        void cancel() {
            assertThrows(IllegalArgumentException.class, () -> service.cancel("r", "c"));
            when(jdbc.update(contains("status='CANCELLED'"), any(Object[].class))).thenReturn(1);
            assertDoesNotThrow(() -> service.cancel("r", "c"));
        }

        @Test
        @DisplayName("Given chiến dịch đến hạn When quét Then giao thông báo và đánh dấu QUEUED")
        void queueScheduled() {
            var full = new HashMap<String, Object>();
            full.put("id", "c1");
            full.put("round_id", "r");
            full.put("subject", "S");
            full.put("message", "M");
            full.put("audience", "ALL");
            full.put("step_key", "step");
            full.put("priority", "HIGH");
            full.put("round_name", "Đợt");
            full.put("step_name", "Mốc");
            full.put("opens_at", Timestamp.from(OffsetDateTime.parse("2026-01-01T00:00:00Z").toInstant()));
            full.put("closes_at", OffsetDateTime.parse("2026-01-02T00:00:00Z"));
            var bare = new HashMap<String, Object>();
            bare.put("id", "c2");
            bare.put("round_id", "r");
            bare.put("round_name", "Đợt");
            List<Map<String, Object>> rows = List.of(full, bare);
            when(jdbc.queryForList(contains("SKIP LOCKED"))).thenReturn(rows);
            when(notifications.deliver(any())).thenReturn(4);
            service.queueScheduled();
            ArgumentCaptor<NotificationService.Notice> notice = ArgumentCaptor.forClass(NotificationService.Notice.class);
            verify(notifications, times(2)).deliver(notice.capture());
            assertEquals("01/01/2026 07:00", notice.getAllValues().get(0).vars().get("batDau"));
            assertEquals("campaign", notice.getAllValues().get(1).stepKey());
            verify(jdbc).update(contains("status='QUEUED'"), eq(4), eq("c1"));
            verify(jdbc).update(contains("status='QUEUED'"), eq(4), eq("c2"));
        }
    }
}
