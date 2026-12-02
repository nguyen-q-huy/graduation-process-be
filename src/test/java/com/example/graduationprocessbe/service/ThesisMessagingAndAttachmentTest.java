package com.example.graduationprocessbe.service;

import com.example.graduationprocessbe.entity.User;
import com.example.graduationprocessbe.exception.ResourceNotFoundException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.core.io.Resource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("Tin nhắn và tệp đính kèm đồ án")
class ThesisMessagingAndAttachmentTest {

    @Nested
    @DisplayName("ThesisAttachmentService")
    class Attachments {
        @TempDir Path dir;
        static final String THESIS = "11111111-2222-3333-4444-555555555555";

        ThesisAttachmentService service() {
            return new ThesisAttachmentService(dir.toString());
        }

        MockMultipartFile pdf(String name, String content) {
            return new MockMultipartFile("file", name, "application/pdf", content.getBytes(StandardCharsets.US_ASCII));
        }

        @Test
        @DisplayName("Given file rỗng hoặc null When lưu Then báo lỗi")
        void emptyFile() {
            assertThrows(IllegalArgumentException.class, () -> service().store(THESIS, null));
            assertThrows(IllegalArgumentException.class, () -> service().store(THESIS, pdf("a.pdf", "")));
        }

        @Test
        @DisplayName("Given file quá 20MB When lưu Then báo lỗi")
        void tooLarge() {
            MultipartFile big = mock(MultipartFile.class);
            when(big.isEmpty()).thenReturn(false);
            when(big.getSize()).thenReturn(21L * 1024 * 1024);
            assertThrows(IllegalArgumentException.class, () -> service().store(THESIS, big));
        }

        @Test
        @DisplayName("Given nội dung không phải PDF hoặc quá ngắn When lưu Then báo lỗi")
        void notPdf() {
            assertThrows(IllegalArgumentException.class, () -> service().store(THESIS, pdf("a.pdf", "hello world")));
            assertThrows(IllegalArgumentException.class, () -> service().store(THESIS, pdf("a.pdf", "%PD")));
        }

        @Test
        @DisplayName("Given mã đề tài không hợp lệ When lưu Then báo lỗi")
        void badThesisId() {
            assertThrows(IllegalArgumentException.class, () -> service().store("../x", pdf("a.pdf", "%PDF-1.4")));
        }

        @Test
        @DisplayName("Given PDF hợp lệ When lưu rồi tải Then đọc lại đúng tệp với tên đã làm sạch")
        void storeAndLoad() throws IOException {
            var svc = service();
            String stored = svc.store(THESIS, pdf("Báo cáo (v1).PDF", "%PDF-1.4 data"));
            assertTrue(stored.endsWith(".pdf"));
            assertTrue(stored.contains("_B_o_c_o__v1_"));
            Resource resource = svc.load(THESIS, stored);
            assertTrue(resource.exists());
            assertEquals("%PDF-1.4 data", new String(resource.getContentAsByteArray(), StandardCharsets.US_ASCII));
        }

        @Test
        @DisplayName("Given tên rất dài hoặc rỗng/null When lưu Then cắt 80 ký tự hoặc dùng tên mặc định")
        void nameEdgeCases() throws IOException {
            var svc = service();
            String longName = svc.store(THESIS, pdf("a".repeat(200) + ".pdf", "%PDF-1"));
            assertEquals(36 + 1 + 80 + 4, longName.length());
            String blank = svc.store(THESIS, pdf(".pdf", "%PDF-1"));
            assertTrue(blank.endsWith("_bao-cao.pdf"));
            MultipartFile noName = mock(MultipartFile.class);
            when(noName.isEmpty()).thenReturn(false);
            when(noName.getSize()).thenReturn(10L);
            when(noName.getOriginalFilename()).thenReturn(null);
            when(noName.getInputStream()).thenAnswer(i -> new ByteArrayInputStream("%PDF-1".getBytes(StandardCharsets.US_ASCII)));
            assertTrue(svc.store(THESIS, noName).endsWith("_bao-cao.pdf"));
        }

        @Test
        @DisplayName("Given tên tệp sai định dạng hoặc không tồn tại When tải Then báo lỗi")
        void loadErrors() {
            var svc = service();
            assertThrows(IllegalArgumentException.class, () -> svc.load(THESIS, "../../etc/passwd"));
            assertThrows(ResourceNotFoundException.class,
                    () -> svc.load(THESIS, "11111111-2222-3333-4444-555555555555_x.pdf"));
        }

        @Test
        @DisplayName("Given mã đề tài và tên tệp When tạo URL Then đúng đường dẫn API")
        void url() {
            assertEquals("/api/theses/t1/attachments/f.pdf", ThesisAttachmentService.urlOf("t1", "f.pdf"));
        }
    }

    @Nested
    @DisplayName("ThesisMessageService")
    class Messages {
        @Mock JdbcTemplate jdbc;
        @Mock ThesisProcessService theses;

        ThesisMessageService service() {
            return new ThesisMessageService(jdbc, theses);
        }

        User me(String fullName) {
            User u = new User();
            u.setId("me");
            u.setUsername("uname");
            u.setFullName(fullName);
            return u;
        }

        void stubThesis(String lecturerId, boolean member, List<String> students, List<String> staff) {
            List<String> lecturers = lecturerId == null ? List.of() : List.of(lecturerId);
            when(jdbc.queryForList(contains("SELECT lecturer_id"), eq(String.class), any(Object[].class))).thenReturn(lecturers);
            when(jdbc.queryForObject(contains("FROM members WHERE thesis_id=? AND user_id=?"), eq(Boolean.class), any(Object[].class)))
                    .thenReturn(member);
            when(jdbc.queryForList(contains("SELECT user_id FROM members"), eq(String.class), any(Object[].class))).thenReturn(students);
            when(jdbc.queryForList(contains("SELECT DISTINCT ur.user_id"), eq(String.class), any(Object[].class))).thenReturn(staff);
            when(jdbc.queryForObject(contains("SELECT title"), eq(String.class), any(Object[].class))).thenReturn("Đề tài");
            Map<String, Object> saved = Map.of("id", "x");
            when(jdbc.queryForMap(contains("FROM thesis_messages WHERE id=?"), any(Object[].class))).thenReturn(saved);
        }

        @Test
        @DisplayName("Given lần gọi đầu When liệt kê Then tạo bảng một lần và truy vấn tin nhắn")
        void listCreatesTableOnce() {
            List<Map<String, Object>> rows = List.of(Map.of("id", "1"));
            when(jdbc.queryForList(contains("FROM thesis_messages WHERE thesis_id=?"), any(Object[].class))).thenReturn(rows);
            var svc = service();
            assertEquals(rows, svc.list("t", me("A")));
            svc.list("t", me("A"));
            verify(jdbc, times(3)).execute(anyString());
            verify(theses, times(2)).getThesis("t");
        }

        @Test
        @DisplayName("Given đầu vào sai When gửi Then báo lỗi")
        void invalidInput() {
            var svc = service();
            assertThrows(IllegalArgumentException.class, () -> svc.post("t", me("A"), "hi", "NOPE", false));
            assertThrows(IllegalArgumentException.class, () -> svc.post("t", me("A"), "   ", null, false));
            assertThrows(IllegalArgumentException.class, () -> svc.post("t", me("A"), null, "ALL", false));
            assertThrows(IllegalArgumentException.class, () -> svc.post("t", me("A"), "x".repeat(4001), "ALL", false));
        }

        @Test
        @DisplayName("Given người ngoài đồ án When gửi Then bị từ chối")
        void outsider() {
            stubThesis("lect", false, List.of(), List.of());
            assertThrows(AccessDeniedException.class, () -> service().post("t", me("A"), "hi", "ALL", false));
        }

        @Test
        @DisplayName("Given sinh viên gửi tới tất cả When gửi Then thông báo cho SV khác, GVHD và Khoa nhưng không cho chính mình")
        void studentToAll() {
            stubThesis("lect", true, List.of("me", "s2"), List.of("fac"));
            var result = service().post("t", me("Nguyễn A"), " nội dung ", null, false);
            assertEquals("x", result.get("id"));
            verify(jdbc, times(3)).update(contains("INSERT INTO notifications"), any(Object[].class));
        }

        @Test
        @DisplayName("Given giảng viên gửi riêng cho sinh viên When gửi Then chỉ sinh viên nhận với ưu tiên cao")
        void lecturerToStudent() {
            stubThesis("me", false, List.of("s1"), List.of("fac"));
            service().post("t", me(null), "x".repeat(300), "student", false);
            ArgumentCaptor<Object[]> args = ArgumentCaptor.forClass(Object[].class);
            verify(jdbc, times(1)).update(contains("INSERT INTO notifications"), args.capture());
            assertTrue(java.util.Arrays.asList(args.getValue()).contains("HIGH"));
        }

        @Test
        @DisplayName("Given Khoa gửi cho giảng viên When gửi Then chỉ GVHD nhận")
        void facultyToLecturer() {
            stubThesis("lect", false, List.of("s1"), List.of("fac"));
            service().post("t", me("F"), "hi", "LECTURER", true);
            verify(jdbc, times(1)).update(contains("INSERT INTO notifications"), any(Object[].class));
        }

        @Test
        @DisplayName("Given sinh viên gửi cho Khoa và đồ án chưa có GVHD When gửi Then chỉ nhân viên Khoa nhận")
        void toFacultyWithoutLecturer() {
            stubThesis(null, true, List.of("s1"), List.of("fac1", "fac2"));
            service().post("t", me("S"), "hi", "FACULTY", false);
            verify(jdbc, times(2)).update(contains("INSERT INTO notifications"), any(Object[].class));
        }
    }
}
