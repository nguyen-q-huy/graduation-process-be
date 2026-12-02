package com.example.graduationprocessbe.service;

import com.example.graduationprocessbe.dto.request.CreateUserRequest;
import com.example.graduationprocessbe.entity.Department;
import com.example.graduationprocessbe.exception.ApplicationException;
import com.example.graduationprocessbe.repository.DepartmentRepository;
import com.example.graduationprocessbe.repository.UserRepository;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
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
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("UserImportService")
class UserImportServiceTest {
    @Mock UserService userService;
    @Mock UserRepository users;
    @Mock DepartmentRepository departments;
    @InjectMocks UserImportService service;

    static MockMultipartFile excel(String name, String[]... rows) throws IOException {
        try (Workbook book = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            Sheet sheet = book.createSheet("s");
            sheet.createRow(0).createCell(0).setCellValue("header");
            int r = 1;
            for (String[] values : rows) {
                if (values == null) {
                    r++;
                    continue;
                }
                Row row = sheet.createRow(r++);
                for (int c = 0; c < values.length; c++) row.createCell(c).setCellValue(values[c]);
            }
            book.write(out);
            return new MockMultipartFile("file", name, "application/octet-stream", out.toByteArray());
        }
    }

    static String[] row(String user, String name, String email, String phone, String type, String dept, String pw) {
        return new String[]{user, name, email, phone, type, dept, pw};
    }

    @Test
    @DisplayName("template tạo file Excel có danh sách khoa")
    void template() throws IOException {
        Department d = new Department();
        d.setDeptCode("CNTT");
        d.setDeptName("Công nghệ");
        when(departments.findAll()).thenReturn(List.of(d));
        byte[] bytes = service.template();
        try (Workbook book = new XSSFWorkbook(new ByteArrayInputStream(bytes))) {
            assertEquals(2, book.getNumberOfSheets());
            assertEquals("CNTT", book.getSheetAt(1).getRow(7).getCell(0).getStringCellValue());
        }
    }

    @Nested
    @DisplayName("Đọc file")
    class Reading {
        @Test
        @DisplayName("File null / rỗng / sai đuôi")
        void invalidFile() {
            assertThrows(ApplicationException.class, () -> service.importUsers(null, true));
            assertThrows(ApplicationException.class,
                () -> service.importUsers(new MockMultipartFile("f", "a.xlsx", "x", new byte[0]), true));
            assertThrows(ApplicationException.class,
                () -> service.importUsers(new MockMultipartFile("f", "a.txt", "x", new byte[]{1}), true));
            assertThrows(ApplicationException.class,
                () -> service.importUsers(new MockMultipartFile("f", null, "x", new byte[]{1}), true));
        }

        @Test
        @DisplayName("File hỏng / lỗi IO")
        void corrupt() throws IOException {
            assertThrows(ApplicationException.class,
                () -> service.importUsers(new MockMultipartFile("f", "a.xlsx", "x", new byte[]{1, 2, 3}), true));
            MultipartFile broken = mock(MultipartFile.class);
            when(broken.getOriginalFilename()).thenReturn("a.xlsx");
            when(broken.isEmpty()).thenReturn(false);
            when(broken.getInputStream()).thenThrow(new IOException("x"));
            assertThrows(ApplicationException.class, () -> service.importUsers(broken, true));
        }

        @Test
        @DisplayName("File không có dòng dữ liệu")
        void noRows() throws IOException {
            assertThrows(ApplicationException.class, () -> service.importUsers(excel("a.xlsx", (String[]) null), true));
        }

        @Test
        @DisplayName("Quá 2000 dòng")
        void tooMany() throws IOException {
            String[][] rows = new String[2001][];
            for (int i = 0; i < rows.length; i++) rows[i] = row("u" + i, "N", "u" + i + "@x.com", "", "SV", "", "123456");
            ApplicationException ex = assertThrows(ApplicationException.class,
                () -> service.importUsers(excel("a.xlsx", rows), true));
            assertTrue(ex.getMessage().contains("2000"));
        }
    }

    @Nested
    @DisplayName("Kiểm tra dữ liệu (dry run)")
    class Validation {
        @Test
        @DisplayName("Các dòng hợp lệ với alias loại tài khoản và mật khẩu mặc định")
        void valid() throws IOException {
            when(departments.findByDeptCodeIgnoreCase("CNTT")).thenReturn(Optional.of(new Department()));
            var result = service.importUsers(excel("a.xlsx",
                row("sv0001", "A", "a@x.com", "09", "sinh viên", "CNTT", ""),
                new String[]{"", "", "", "", "", "", ""},
                row("gv001", "B", "b@x.com", "", "GV", "cntt", "secret1"),
                row("gv002", "C", "c@x.com", "", "Giảng viên", "", "secret1"),
                row("sv002", "D", "d@x.com", "", "sv", "", "secret1"),
                row("sv003", "E", "e@x.com", "", "STUDENT", "", "secret1")), true);
            assertEquals(5, result.total());
            assertEquals(5, result.valid());
            assertEquals(0, result.invalid());
            assertTrue(result.dryRun());
            assertEquals("VALID", result.rows().getFirst().status());
            assertEquals("LECTURER", result.rows().get(1).userType());
            verifyNoInteractions(userService);
        }

        @Test
        @DisplayName("Tất cả loại lỗi dữ liệu")
        void errors() throws IOException {
            when(users.existsByUsername("exists")).thenReturn(true);
            when(users.existsByEmail("exist@x.com")).thenReturn(true);
            var result = service.importUsers(excel("a.xlsx",
                row("", "", "", "0900", "", "", "123456"),
                row("x".repeat(51), "N".repeat(101), "e".repeat(121), "1".repeat(31), "ROBOT", "NOPE", "123"),
                row("has space", "N", "bad-email", "", "SV", "", "x".repeat(101)),
                row("exists", "N", "exist@x.com", "", "SV", "", "123456"),
                row("dup", "N", "dup@x.com", "", "SV", "", "123456"),
                row("DUP", "N", "dup@x.com", "", "SV", "NOPE", "123456"),
                row("short", "N", "s@x.com", "", "SV", "", "")), true);
            assertEquals(6, result.invalid());
            assertEquals(1, result.valid());
            String all = String.join("|", result.rows().stream().map(r -> r.message()).toList());
            for (String part : List.of("Thiếu tên đăng nhập", "quá 50", "khoảng trắng", "đã tồn tại", "Trùng tên đăng nhập với dòng",
                "Trùng email với dòng", "Thiếu họ tên", "quá 100", "Thiếu email", "Email không hợp lệ", "quá 30",
                "STUDENT hoặc LECTURER", "Mã khoa không tồn tại", "từ 6 đến 100", "lấy theo tên đăng nhập"))
                assertTrue(all.contains(part), part);
            assertEquals("INVALID", result.rows().getFirst().status());
        }
    }

    @Nested
    @DisplayName("Nhập thật")
    class Real {
        @Test
        @DisplayName("Tạo thành công và tách các loại lỗi")
        void mixed() throws IOException {
            Department d = new Department();
            d.setId("dep1");
            when(departments.findByDeptCodeIgnoreCase("CNTT")).thenReturn(Optional.of(d));
            when(userService.createUser(any(CreateUserRequest.class)))
                .thenReturn(null)
                .thenThrow(new ApplicationException("X", "đã có", org.springframework.http.HttpStatus.BAD_REQUEST))
                .thenThrow(new IllegalStateException("db"));

            var result = service.importUsers(excel("a.xls".replace(".xls", ".xlsx"),
                row("u1", "A", "a@x.com", "", "SV", "CNTT", "123456"),
                row("u2", "B", "b@x.com", "090", "SV", "", "123456"),
                row("u3", "C", "c@x.com", "", "GV", "", "123456"),
                row("", "D", "d@x.com", "", "SV", "", "123456")), false);

            assertEquals(1, result.created());
            assertEquals(2, result.failed());
            assertEquals(3, result.valid());
            assertEquals(1, result.invalid());
            assertFalse(result.dryRun());
            assertEquals("CREATED", result.rows().get(0).status());
            assertEquals("đã có", result.rows().get(1).message());
            assertEquals("Không tạo được tài khoản", result.rows().get(2).message());
            ArgumentCaptor<CreateUserRequest> cap = ArgumentCaptor.forClass(CreateUserRequest.class);
            verify(userService, times(3)).createUser(cap.capture());
            assertEquals("dep1", cap.getAllValues().get(0).getDepartmentId());
            assertNull(cap.getAllValues().get(0).getPhone());
            assertEquals("090", cap.getAllValues().get(1).getPhone());
        }
    }
}
