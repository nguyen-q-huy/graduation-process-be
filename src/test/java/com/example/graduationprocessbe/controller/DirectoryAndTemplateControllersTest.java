package com.example.graduationprocessbe.controller;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.example.graduationprocessbe.dto.ApiResponseWrapper;
import com.example.graduationprocessbe.entity.User;
import com.example.graduationprocessbe.service.CurrentUserService;
import java.sql.ResultSet;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.TestingAuthenticationToken;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("LecturerDirectoryController và DocumentTemplateController")
class DirectoryAndTemplateControllersTest {

    @Mock JdbcTemplate jdbc;
    @Mock CurrentUserService currentUserService;

    private User user(String id) {
        User u = new User();
        u.setId(id);
        return u;
    }

    private void loginAs(User u) {
        when(currentUserService.getCurrentUser()).thenReturn(Optional.ofNullable(u));
    }

    @Nested
    @DisplayName("LecturerDirectoryController")
    class Directory {
        LecturerDirectoryController c;
        final TestingAuthenticationToken staff = new TestingAuthenticationToken("s", "p", "ROLE_FACULTY_STAFF");
        final TestingAuthenticationToken lecturer = new TestingAuthenticationToken("l", "p", "ROLE_LECTURER");

        @BeforeEach
        void init() {
            c = new LecturerDirectoryController(jdbc, currentUserService);
        }

        private ResultSet rs(Map<String, Object> values) throws Exception {
            ResultSet rs = mock(ResultSet.class);
            when(rs.getString(anyString())).thenAnswer(i -> (String) values.get(i.getArgument(0)));
            when(rs.getInt(anyString())).thenAnswer(i -> (Integer) values.get(i.getArgument(0)));
            when(rs.getBoolean(anyString())).thenAnswer(i -> (Boolean) values.get(i.getArgument(0)));
            return rs;
        }

        private void feed(String sqlPart, Object... rows) {
            doAnswer(inv -> {
                RowCallbackHandler h = inv.getArgument(1);
                for (Object row : rows) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> m = (Map<String, Object>) row;
                    h.processRow(rs(m));
                }
                return null;
            }).when(jdbc).query(contains(sqlPart), any(RowCallbackHandler.class), any(Object[].class));
        }

        @Test
        @DisplayName("Danh sách giảng viên gom chuyên môn, đề tài và sắp xếp theo tên")
        void list() {
            Map<String, Object> l1 = new HashMap<>(Map.of("id", "1", "username", "b", "full_name", "Nguyễn Văn Bình", "email", "b@x"));
            Map<String, Object> l2 = new HashMap<>(Map.of("id", "2", "username", "a", "full_name", "Trần Thị An", "email", "a@x"));
            feed("FROM users u", l1, l2);
            doAnswer(inv -> {
                RowCallbackHandler h = inv.getArgument(1);
                h.processRow(rs(Map.of("user_id", "1", "tag", "AI")));
                h.processRow(rs(Map.of("user_id", "zz", "tag", "ignored")));
                return null;
            }).when(jdbc).query(contains("lecturer_expertise"), any(RowCallbackHandler.class));
            doAnswer(inv -> {
                RowCallbackHandler h = inv.getArgument(1);
                h.processRow(rs(Map.of("id", "t1", "lecturer_id", "2", "title", "T", "description", "d",
                        "requirements", "r", "max_students", 2, "featured", true)));
                h.processRow(rs(Map.of("id", "t2", "lecturer_id", "none", "title", "T")));
                return null;
            }).when(jdbc).query(contains("lecturer_topics"), any(RowCallbackHandler.class));

            var data = c.list(true).getBody().getData();
            assertEquals(2, data.size());
            assertEquals("Trần Thị An", data.get(0).get("fullName"));
            assertEquals(1, ((List<?>) data.get(0).get("topics")).size());
            assertEquals(List.of("AI"), data.get(1).get("expertise"));
        }

        private LecturerDirectoryController.TopicInput topic(String lecturerId, String title) {
            return new LecturerDirectoryController.TopicInput(lecturerId, title, "d", "r", 1, true);
        }

        @Test
        @DisplayName("Giảng viên tạo đề tài cho chính mình")
        void createOwn() {
            loginAs(user("l1"));
            when(jdbc.queryForObject(contains("MAX(sort_order)"), eq(Integer.class), any())).thenReturn(3);
            when(jdbc.queryForObject(contains("count(*) FROM users"), eq(Integer.class), any())).thenReturn(1);
            ResponseEntity<ApiResponseWrapper<String>> r = c.create(topic(null, " Tiêu đề "), lecturer);
            assertEquals(HttpStatus.OK, r.getStatusCode());
            assertNotNull(r.getBody().getData());
            c.create(topic(" ", "T"), lecturer);
            verify(jdbc, times(4)).update(anyString(), any(Object[].class));
        }

        @Test
        @DisplayName("RBAC: giảng viên không được tạo đề tài cho người khác, nhân viên khoa được")
        void createForOthers() {
            loginAs(user("l1"));
            when(jdbc.queryForObject(contains("count(*) FROM users"), eq(Integer.class), any())).thenReturn(1);
            assertThrows(AccessDeniedException.class, () -> c.create(topic("l2", "T"), lecturer));
            assertEquals(HttpStatus.OK, c.create(topic("l2", "T"), staff).getStatusCode());
        }

        @Test
        @DisplayName("Giảng viên không tồn tại / không hoạt động bị từ chối")
        void lecturerMissing() {
            loginAs(user("l1"));
            when(jdbc.queryForObject(contains("count(*) FROM users"), eq(Integer.class), any())).thenReturn(0);
            assertThrows(IllegalArgumentException.class, () -> c.create(topic(null, "T"), lecturer));
            when(jdbc.queryForObject(contains("count(*) FROM users"), eq(Integer.class), any())).thenReturn(null);
            assertThrows(IllegalArgumentException.class, () -> c.create(topic(null, "T"), lecturer));
        }

        @Test
        @DisplayName("Chưa đăng nhập bị từ chối")
        void notLoggedIn() {
            loginAs(null);
            assertThrows(AccessDeniedException.class, () -> c.create(topic(null, "T"), lecturer));
        }

        @Test
        @DisplayName("Validate đề tài")
        void validation() {
            loginAs(user("l1"));
            when(jdbc.queryForObject(contains("count(*) FROM users"), eq(Integer.class), any())).thenReturn(1);
            String big = "x".repeat(20001);
            assertThrows(IllegalArgumentException.class, () -> c.create(topic(null, null), lecturer));
            assertThrows(IllegalArgumentException.class, () -> c.create(topic(null, "x".repeat(2001)), lecturer));
            assertThrows(IllegalArgumentException.class, () -> c.create(
                    new LecturerDirectoryController.TopicInput(null, "t", big, null, 1, null), lecturer));
            assertThrows(IllegalArgumentException.class, () -> c.create(
                    new LecturerDirectoryController.TopicInput(null, "t", null, "y".repeat(4001), 1, null), lecturer));
            assertThrows(IllegalArgumentException.class, () -> c.create(
                    new LecturerDirectoryController.TopicInput(null, "t", null, null, 3, null), lecturer));
            assertThrows(IllegalArgumentException.class, () -> c.create(
                    new LecturerDirectoryController.TopicInput(null, "t", null, null, 0, null), lecturer));
            // maxStudents null mặc định là 1
            when(jdbc.queryForObject(contains("MAX(sort_order)"), eq(Integer.class), any())).thenReturn(0);
            assertEquals(HttpStatus.OK, c.create(
                    new LecturerDirectoryController.TopicInput(null, "t", null, null, null, null), lecturer).getStatusCode());
        }

        @Test
        @DisplayName("Cập nhật và xóa đề tài: chủ sở hữu, nhân viên khoa, người khác, không tồn tại")
        void updateDelete() {
            loginAs(user("l1"));
            when(jdbc.queryForList(contains("lecturer_topics"), eq(String.class), eq("mine"))).thenReturn(List.of("l1"));
            when(jdbc.queryForList(contains("lecturer_topics"), eq(String.class), eq("theirs"))).thenReturn(List.of("l2"));
            when(jdbc.queryForList(contains("lecturer_topics"), eq(String.class), eq("none"))).thenReturn(List.of());

            c.update("mine", topic(null, "T"), lecturer);
            c.update("theirs", topic(null, "T"), staff);
            assertThrows(AccessDeniedException.class, () -> c.update("theirs", topic(null, "T"), lecturer));
            assertThrows(IllegalArgumentException.class, () -> c.update("none", topic(null, "T"), lecturer));
            c.delete("mine", lecturer);
            verify(jdbc).update(contains("DELETE FROM lecturer_topics"), eq("mine"));
            assertThrows(AccessDeniedException.class, () -> c.delete("theirs", lecturer));
        }

        @Test
        @DisplayName("Cập nhật thẻ chuyên môn: loại trùng/rỗng, giới hạn độ dài và số lượng")
        void expertise() {
            loginAs(user("l1"));
            when(jdbc.queryForObject(contains("count(*) FROM users"), eq(Integer.class), any())).thenReturn(1);
            List<String> tags = new ArrayList<>(java.util.Arrays.asList(" AI ", "AI", "", null, "ML"));
            c.expertise("l1", new LecturerDirectoryController.ExpertiseInput(tags), lecturer);
            verify(jdbc, times(2)).update(contains("INSERT INTO lecturer_expertise"), any(Object[].class));
            c.expertise("l1", new LecturerDirectoryController.ExpertiseInput(null), lecturer);

            assertThrows(IllegalArgumentException.class, () -> c.expertise("l1",
                    new LecturerDirectoryController.ExpertiseInput(List.of("x".repeat(101))), lecturer));
            List<String> many = new ArrayList<>();
            for (int i = 0; i < 11; i++) many.add("t" + i);
            assertThrows(IllegalArgumentException.class, () -> c.expertise("l1",
                    new LecturerDirectoryController.ExpertiseInput(many), lecturer));
            assertThrows(AccessDeniedException.class, () -> c.expertise("other",
                    new LecturerDirectoryController.ExpertiseInput(List.of()), lecturer));
        }
    }

    @Nested
    @DisplayName("DocumentTemplateController")
    class Templates {
        DocumentTemplateController c;
        byte[] validDocx;

        @BeforeEach
        void init() throws Exception {
            c = new DocumentTemplateController(jdbc, currentUserService);
            loginAs(user("admin"));
            var doc = new org.apache.poi.xwpf.usermodel.XWPFDocument();
            doc.createParagraph().createRun().setText("x");
            var o = new java.io.ByteArrayOutputStream();
            doc.write(o);
            doc.close();
            validDocx = o.toByteArray();
        }

        private Map<String, Object> row(Object... kv) {
            Map<String, Object> m = new HashMap<>();
            for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
            return m;
        }

        @Test
        @DisplayName("Danh sách tự tạo mẫu mặc định và đánh dấu built_in")
        void list() {
            List<Map<String, Object>> rows = new ArrayList<>();
            rows.add(row("code", "DECUONG"));
            rows.add(row("code", "CUSTOM"));
            when(jdbc.queryForList(contains("LEFT JOIN users"))).thenReturn(rows);
            var data = c.list().getBody().getData();
            assertEquals(true, data.get(0).get("built_in"));
            assertEquals(false, data.get(1).get("built_in"));
            verify(jdbc, times(3)).update(contains("INSERT INTO document_templates"), any(Object[].class));
        }

        @Test
        @DisplayName("ensureDefaults: cập nhật mẫu mặc định cũ, giữ mẫu đã tùy chỉnh, chuyển mẫu legacy")
        void ensureDefaultsBranches() {
            when(jdbc.queryForList(contains("md5(content)"), eq("DECUONG")))
                    .thenReturn(List.of(row("is_default", true, "digest", "different")));
            when(jdbc.queryForList(contains("md5(content)"), eq("GIAITRINH_1")))
                    .thenReturn(List.of(row("is_default", false, "digest", "different")));
            when(jdbc.queryForList(contains("md5(content)"), eq("GIAITRINH_2")))
                    .thenReturn(List.of(row("is_default", true, "digest", "different")));
            when(jdbc.queryForList(contains("code='GIAITRINH'")))
                    .thenReturn(List.of(row("is_default", false, "file_name", "f.docx", "content", new byte[] {1})));
            when(jdbc.queryForObject(contains("GIAITRINH_2'"), eq(Integer.class))).thenReturn(0);
            c.list();
            verify(jdbc, times(2)).update(contains("UPDATE document_templates SET file_name=?,content=?,updated_at"), any(Object[].class));
            verify(jdbc).update(contains("VALUES('GIAITRINH_2'"), any(Object[].class));
            verify(jdbc).update(contains("DELETE FROM document_templates WHERE code='GIAITRINH'"));
        }

        @Test
        @DisplayName("Legacy mặc định hoặc GIAITRINH_2 đã có thì chỉ xóa")
        void legacyDefault() {
            when(jdbc.queryForList(contains("code='GIAITRINH'")))
                    .thenReturn(List.of(row("is_default", true)));
            c.list();
            verify(jdbc, never()).update(contains("VALUES('GIAITRINH_2'"), any(Object[].class));
            verify(jdbc).update(contains("DELETE FROM document_templates WHERE code='GIAITRINH'"));
        }

        @Test
        @DisplayName("Tải mẫu: có tệp, không có dòng, thiếu nội dung")
        void download() {
            when(jdbc.queryForList(contains("file_name,content"), eq("A")))
                    .thenReturn(List.of(row("file_name", "a.docx", "content", new byte[] {1, 2})));
            when(jdbc.queryForList(contains("file_name,content"), eq("B"))).thenReturn(List.of());
            when(jdbc.queryForList(contains("file_name,content"), eq("C")))
                    .thenReturn(List.of(row("file_name", "c.docx")));
            when(jdbc.queryForList(contains("file_name,content"), eq("D")))
                    .thenReturn(List.of(row("content", new byte[] {1})));
            assertEquals(HttpStatus.OK, c.download("A").getStatusCode());
            assertEquals(HttpStatus.NOT_FOUND, c.download("B").getStatusCode());
            assertEquals(HttpStatus.NOT_FOUND, c.download("C").getStatusCode());
            assertEquals(HttpStatus.NOT_FOUND, c.download("D").getStatusCode());
        }

        @Test
        @DisplayName("Upload mẫu: hợp lệ và các trường hợp bị từ chối")
        void upload() throws Exception {
            when(jdbc.queryForObject(contains("count(*) FROM document_templates"), eq(Integer.class), any())).thenReturn(1);
            MockMultipartFile ok = new MockMultipartFile("file", "m.DOCX", "x", validDocx);
            assertEquals("m.DOCX", c.upload("DECUONG", ok).getBody().getData().get("fileName"));

            assertThrows(IllegalArgumentException.class, () -> c.upload("DECUONG",
                    new MockMultipartFile("file", "m.pdf", "x", validDocx)));
            assertThrows(IllegalArgumentException.class, () -> c.upload("DECUONG",
                    new MockMultipartFile("file", null, "x", validDocx)));
            assertThrows(IllegalArgumentException.class, () -> c.upload("DECUONG",
                    new MockMultipartFile("file", "m.docx", "x", new byte[0])));
            assertThrows(IllegalArgumentException.class, () -> c.upload("DECUONG",
                    new MockMultipartFile("file", "m.docx", "x", new byte[5 * 1024 * 1024 + 1])));
            assertThrows(IllegalArgumentException.class, () -> c.upload("DECUONG",
                    new MockMultipartFile("file", "m.docx", "x", "not a zip".getBytes())));

            when(jdbc.queryForObject(contains("count(*) FROM document_templates"), eq(Integer.class), any())).thenReturn(0);
            assertThrows(IllegalArgumentException.class, () -> c.upload("NOPE", ok));
            when(jdbc.queryForObject(contains("count(*) FROM document_templates"), eq(Integer.class), any())).thenReturn(null);
            assertThrows(IllegalArgumentException.class, () -> c.upload("NOPE", ok));
        }

        @Test
        @DisplayName("Tạo mẫu mới: có/không tệp và các lỗi đầu vào")
        void create() throws Exception {
            when(jdbc.queryForObject(contains("count(*) FROM document_templates"), eq(Integer.class), any())).thenReturn(0);
            assertEquals(false, c.create("my_tpl", " Tên ", null).getBody().getData().get("hasFile"));
            assertEquals(false, c.create("my_tpl", "Tên", new MockMultipartFile("file", new byte[0])).getBody().getData().get("hasFile"));
            assertEquals(true, c.create("MY_TPL", "Tên", new MockMultipartFile("file", "a.docx", "x", validDocx))
                    .getBody().getData().get("hasFile"));
            assertThrows(IllegalArgumentException.class,
                    () -> c.create("MY_TPL", "Tên", new MockMultipartFile("file", "", "x", validDocx)));

            assertThrows(IllegalArgumentException.class, () -> c.create(null, "n", null));
            assertThrows(IllegalArgumentException.class, () -> c.create("1bad", "n", null));
            assertThrows(IllegalArgumentException.class, () -> c.create("OK_CODE", null, null));
            assertThrows(IllegalArgumentException.class, () -> c.create("OK_CODE", " ", null));
            assertThrows(IllegalArgumentException.class, () -> c.create("OK_CODE", "n".repeat(151), null));
            assertThrows(IllegalArgumentException.class, () -> c.create("OK_CODE", "n",
                    new MockMultipartFile("file", "a.txt", "x", validDocx)));
            assertThrows(IllegalArgumentException.class, () -> c.create("OK_CODE", "n",
                    new MockMultipartFile("file", "a.docx", "x", new byte[5 * 1024 * 1024 + 1])));
            when(jdbc.queryForObject(contains("count(*) FROM document_templates"), eq(Integer.class), any())).thenReturn(1);
            assertThrows(IllegalArgumentException.class, () -> c.create("OK_CODE", "n", null));
        }

        @Test
        @DisplayName("Xóa mẫu: chặn mẫu có sẵn, đang dùng, không tồn tại")
        void delete() {
            assertThrows(IllegalArgumentException.class, () -> c.delete("DECUONG"));
            when(jdbc.queryForObject(contains("workflow_steps"), eq(Integer.class), any())).thenReturn(1);
            assertThrows(IllegalArgumentException.class, () -> c.delete("CUSTOM"));
            when(jdbc.queryForObject(contains("workflow_steps"), eq(Integer.class), any())).thenReturn(0);
            when(jdbc.update(contains("DELETE FROM document_templates WHERE code=?"), eq("CUSTOM"))).thenReturn(0);
            assertThrows(IllegalArgumentException.class, () -> c.delete("CUSTOM"));
            when(jdbc.update(contains("DELETE FROM document_templates WHERE code=?"), eq("CUSTOM"))).thenReturn(1);
            when(jdbc.update(contains("DELETE FROM document_templates WHERE code=?"), eq("CUS\"TOM"))).thenReturn(1);
            assertEquals(HttpStatus.OK, c.delete("CUS\"TOM").getStatusCode());
            when(jdbc.queryForObject(contains("workflow_steps"), eq(Integer.class), any())).thenReturn(null);
            assertEquals(HttpStatus.OK, c.delete("CUSTOM").getStatusCode());
        }

        @Test
        @DisplayName("Reset về mặc định; mã lạ bị từ chối; user rỗng vẫn chạy")
        void reset() throws Exception {
            assertEquals("DECUONG", c.reset("DECUONG").getBody().getData().get("code"));
            assertThrows(IllegalArgumentException.class, () -> c.reset("UNKNOWN"));
            loginAs(null);
            c.reset("GIAITRINH_1");
            verify(jdbc, times(2)).update(contains("is_default=true,updated_by"), any(Object[].class));
        }
    }
}
