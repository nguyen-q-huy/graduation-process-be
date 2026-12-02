package com.example.graduationprocessbe.service;

import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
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
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("WorkflowMailService")
class WorkflowMailServiceTest {
    @Mock JdbcTemplate jdbc;
    @Mock JavaMailSender sender;

    WorkflowMailService service;

    @BeforeEach
    void setUp() {
        service = new WorkflowMailService(jdbc, sender);
        ReflectionTestUtils.setField(service, "enabled", true);
        ReflectionTestUtils.setField(service, "from", "noreply@x.vn");
        ReflectionTestUtils.setField(service, "frontendUrl", "http://fe.local/");
        when(sender.createMimeMessage()).thenAnswer(i -> new MimeMessage((Session) null));
    }

    @Test
    @DisplayName("Given cấu hình bật/tắt hoặc thiếu from When kiểm tra Then isEnabled đúng")
    void isEnabled() {
        assertTrue(service.isEnabled());
        ReflectionTestUtils.setField(service, "from", " ");
        assertFalse(service.isEnabled());
        ReflectionTestUtils.setField(service, "from", null);
        assertFalse(service.isEnabled());
        ReflectionTestUtils.setField(service, "from", "a@x");
        ReflectionTestUtils.setField(service, "enabled", false);
        assertFalse(service.isEnabled());
    }

    @Nested
    @DisplayName("enqueue / sendNow / render")
    class Queueing {
        @Test
        @DisplayName("Given email trống When xếp hàng Then bỏ qua")
        void blankEmail() {
            service.enqueue(new WorkflowMailService.Mail("r", "s", "e", "u", null, "S", "T", null, null, null, null));
            service.enqueue(new WorkflowMailService.Mail("r", "s", "e", "u", " ", "S", "T", null, null, null, null));
            verifyNoInteractions(jdbc);
        }

        @Test
        @DisplayName("Given mail hợp lệ When xếp hàng Then chèn vào outbox với ưu tiên mặc định và CC rỗng thành null")
        void enqueue() {
            service.enqueue(new WorkflowMailService.Mail("r", "s", "e".repeat(80), "u", " a@x.vn ", "S", "Nội dung", "/l", null, " ", "b@x.vn"));
            ArgumentCaptor<Object[]> args = ArgumentCaptor.forClass(Object[].class);
            verify(jdbc).update(contains("workflow_mail_outbox"), args.capture());
            List<Object> values = Arrays.asList(args.getValue());
            assertTrue(values.contains("a@x.vn"));
            assertTrue(values.contains("NORMAL"));
            assertEquals(60, ((String) values.get(3)).length());
            assertNull(values.get(9));
            assertTrue(((String) values.get(7)).contains("http://fe.local/l"));
        }

        @Test
        @DisplayName("Given hệ thống tắt mail When gửi thử Then báo lỗi")
        void sendNowDisabled() {
            ReflectionTestUtils.setField(service, "enabled", false);
            assertThrows(IllegalArgumentException.class, () -> service.sendNow("a@x.vn", "S", "T", null));
        }

        @Test
        @DisplayName("Given mail bật When gửi thử Then gửi thông qua JavaMailSender")
        void sendNow() {
            service.sendNow("a@x.vn", "S", "T", "/l");
            verify(sender).send(any(MimeMessage.class));
        }

        @Test
        @DisplayName("Given máy chủ lỗi When gửi thử Then ném IllegalArgumentException có lý do")
        void sendNowFails() {
            doThrow(new MailSendException("down")).when(sender).send(any(MimeMessage.class));
            var ex = assertThrows(IllegalArgumentException.class, () -> service.sendNow("a@x.vn", "S", "T", null));
            assertTrue(ex.getMessage().contains("down"));
        }

        @Test
        @DisplayName("Given có/không có link When render Then nút chỉ xuất hiện khi có link và tiêu đề được escape")
        void render() {
            String withLink = service.render("<T>", "nội dung", "/path");
            assertTrue(withLink.contains("http://fe.local/path"));
            assertTrue(withLink.contains("&lt;T&gt;"));
            assertFalse(service.render("T", "x", " ").contains("Xem chi tiết"));
            assertFalse(service.render("T", "x", null).contains("Xem chi tiết"));
        }

        @Test
        @DisplayName("Given các dạng link When absolute Then chuẩn hoá về URL tuyệt đối")
        void absolute() {
            assertNull(service.absolute(null));
            assertEquals(" ", service.absolute(" "));
            assertEquals("https://a.b/c", service.absolute("https://a.b/c"));
            assertEquals("http://fe.local/a", service.absolute("a"));
            assertEquals("http://fe.local/a", service.absolute("/a"));
        }
    }

    @Nested
    @DisplayName("normalizeAddresses")
    class Addresses {
        @Test
        @DisplayName("Given rỗng hoặc chỉ dấu phân cách When chuẩn hoá Then null")
        void empty() {
            assertNull(WorkflowMailService.normalizeAddresses(null, "CC"));
            assertNull(WorkflowMailService.normalizeAddresses("  ", "CC"));
            assertNull(WorkflowMailService.normalizeAddresses(" , ; ", "CC"));
        }

        @Test
        @DisplayName("Given danh sách trùng/hoa thường When chuẩn hoá Then gộp, hạ chữ thường")
        void normalized() {
            assertEquals("a@x.vn, b@x.vn", WorkflowMailService.normalizeAddresses("A@x.vn; b@x.vn,a@X.vn", "CC"));
        }

        @Test
        @DisplayName("Given địa chỉ sai hoặc quá 20 When chuẩn hoá Then báo lỗi")
        void invalid() {
            assertThrows(IllegalArgumentException.class, () -> WorkflowMailService.normalizeAddresses("bad", "CC"));
            String many = String.join(",", java.util.stream.IntStream.range(0, 21).mapToObj(i -> "u" + i + "@x.vn").toList());
            assertThrows(IllegalArgumentException.class, () -> WorkflowMailService.normalizeAddresses(many, "CC"));
        }
    }

    @Nested
    @DisplayName("deliverPending")
    class Delivery {
        Map<String, Object> row(String id, int attempts, String cc, String bcc) {
            var m = new HashMap<String, Object>();
            m.put("id", id);
            m.put("recipient_email", "a@x.vn");
            m.put("cc", cc);
            m.put("bcc", bcc);
            m.put("subject", "S");
            m.put("body", "<p>B</p>");
            m.put("attempts", attempts);
            return m;
        }

        @Test
        @DisplayName("Given tắt mail When chạy Then không làm gì")
        void disabled() {
            ReflectionTestUtils.setField(service, "enabled", false);
            service.deliverPending();
            verifyNoInteractions(jdbc);
        }

        @Test
        @DisplayName("Given lô thư gồm thành công, lỗi tạm thời và lỗi hết lượt When chạy Then cập nhật SENT/PENDING/FAILED")
        void batch() {
            List<Map<String, Object>> batch = List.of(row("ok", 1, "c@x.vn, d@x.vn", "e@x.vn"), row("retry", 2, null, " "),
                    row("dead", 5, null, null));
            when(jdbc.queryForList(contains("RETURNING"), any(Object[].class))).thenReturn(batch);
            var calls = new int[]{0};
            doAnswer(i -> {
                if (calls[0]++ > 0) throw new MailSendException("smtp");
                return null;
            }).when(sender).send(any(MimeMessage.class));
            service.deliverPending();
            verify(jdbc).update(contains("status='SENT'"), eq("ok"));
            verify(jdbc).update(contains("status='PENDING',last_error"), eq("smtp"), any(), eq("retry"));
            verify(jdbc).update(contains("status='FAILED',last_error=?"), eq("smtp"), eq("dead"));
            verify(jdbc).update(contains("status='FAILED',last_error=coalesce"), eq(WorkflowMailService.MAX_ATTEMPTS));
        }
    }

    @Test
    @DisplayName("Given các văn bản When dùng tiện ích tĩnh Then escape, nhận dạng rich text và cắt chuỗi đúng")
    void helpers() {
        assertEquals("", WorkflowMailService.escape(null));
        assertEquals("&amp;&lt;&gt;&quot;&#39;", WorkflowMailService.escape("&<>\"'"));
        assertFalse(WorkflowMailService.isRichText(null));
        assertTrue(WorkflowMailService.isRichText("<P>x</P>"));
        assertEquals("", WorkflowMailService.renderMessage(null));
        assertEquals("a b", WorkflowMailService.plainMessage("a b"));
        assertNull(WorkflowMailService.cut(null, 3));
        assertEquals("abc", WorkflowMailService.cut("abcdef", 3));
        assertEquals("ab", WorkflowMailService.cut("ab", 3));
    }
}
