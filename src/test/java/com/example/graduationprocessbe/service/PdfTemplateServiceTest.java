package com.example.graduationprocessbe.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.example.graduationprocessbe.entity.Thesis;
import com.example.graduationprocessbe.entity.User;
import com.example.graduationprocessbe.exception.ResourceNotFoundException;
import com.example.graduationprocessbe.repository.ThesisRepository;
import com.example.graduationprocessbe.service.report.ThesisReportData;
import java.io.ByteArrayOutputStream;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.access.AccessDeniedException;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("PdfTemplateService")
class PdfTemplateServiceTest {

    @Mock ThesisRepository thesisRepository;
    @Mock ThesisProcessService processService;
    @Mock JdbcTemplate jdbc;

    PdfTemplateService service;

    @BeforeEach
    void setUp() {
        service = new PdfTemplateService(thesisRepository, processService, jdbc);
    }

    private Thesis thesis() {
        User student = new User();
        student.setId("s1");
        student.setFullName("Student");
        student.setUsername("sv1");
        User lecturer = new User();
        lecturer.setFullName("Lec");
        Thesis t = new Thesis();
        t.setId("t1");
        t.setTitle("Title");
        t.setStudent(student);
        t.setLecturer(lecturer);
        t.setDescription("desc");
        t.setCurrentStatus("OK");
        t.setCreatedDate(LocalDateTime.of(2026, 1, 1, 0, 0));
        return t;
    }

    private byte[] smallDocx() throws Exception {
        XWPFDocument d = new XWPFDocument();
        d.createParagraph().createRun().setText("hi");
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        d.write(o);
        d.close();
        return o.toByteArray();
    }

    @SuppressWarnings("unchecked")
    private void stubQueries(List<ThesisReportData.Student> members, List<String> submissions) {
        when(jdbc.query(contains("FROM members"), any(RowMapper.class), any(), any())).thenReturn((List) members);
        when(jdbc.queryForList(contains("thesis_submissions"), eq(String.class), any(Object[].class)))
                .thenReturn(submissions);
    }

    @Nested
    @DisplayName("loadData / generateThesisReport")
    class Report {
        @Test
        @DisplayName("Không tìm thấy đề tài -> ResourceNotFoundException")
        void notFound() {
            when(thesisRepository.findById("x")).thenReturn(Optional.empty());
            assertThrows(ResourceNotFoundException.class, () -> service.generateThesisReport("x"));
        }

        @Test
        @DisplayName("Không có quyền xem đề tài -> AccessDenied, không đọc DB")
        void denied() {
            when(processService.getThesis("t1")).thenThrow(new AccessDeniedException("no"));
            assertThrows(AccessDeniedException.class, () -> service.generateThesisReport("t1"));
            verifyNoInteractions(thesisRepository);
        }

        @Test
        @DisplayName("Dùng bài nộp mới nhất làm nội dung")
        void latestSubmission() {
            when(thesisRepository.findById("t1")).thenReturn(Optional.of(thesis()));
            stubQueries(List.of(new ThesisReportData.Student("M", "c")), List.of("<p>new</p>"));
            ThesisReportData d = service.loadData("t1");
            assertEquals("new", d.content());
            assertEquals("M", d.students().get(0).fullName());
            assertEquals("Lec", d.supervisor());
        }

        @Test
        @DisplayName("Không có member/submission: dùng sinh viên đăng ký và mô tả")
        void fallbacks() {
            when(thesisRepository.findById("t1")).thenReturn(Optional.of(thesis()));
            stubQueries(List.of(), List.of());
            ThesisReportData d = service.loadData("t1");
            assertEquals("desc", d.content());
            assertEquals("Student", d.students().get(0).fullName());
        }

        @Test
        @DisplayName("Thesis rỗng các trường")
        void nullFields() {
            Thesis t = new Thesis();
            t.setId("t2");
            when(thesisRepository.findById("t2")).thenReturn(Optional.of(t));
            stubQueries(List.of(), List.of());
            ThesisReportData d = service.loadData("t2");
            assertEquals("", d.supervisor());
            assertTrue(d.students().isEmpty());
            assertNull(d.createdDate());
        }

        @Test
        @DisplayName("Sinh PDF thật từ template.docx")
        void generate() {
            when(thesisRepository.findById("t1")).thenReturn(Optional.of(thesis()));
            stubQueries(List.of(), List.of());
            byte[] pdf = service.generateThesisReport("t1");
            assertEquals("%PDF", new String(pdf, 0, 4));
        }
    }

    @Nested
    @DisplayName("convertDocxToPdf")
    class Convert {
        @Test
        @DisplayName("Đầu vào không hợp lệ -> IllegalArgumentException")
        void invalid() throws Exception {
            assertThrows(IllegalArgumentException.class, () -> service.convertDocxToPdf(null));
            assertThrows(IllegalArgumentException.class, () -> service.convertDocxToPdf(new byte[0]));
            assertThrows(IllegalArgumentException.class, () -> service.convertDocxToPdf(new byte[10 * 1024 * 1024 + 1]));
            assertThrows(IllegalArgumentException.class, () -> service.convertDocxToPdf("not zip".getBytes()));
            java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
            try (java.util.zip.ZipOutputStream z = new java.util.zip.ZipOutputStream(o)) {
                z.putNextEntry(new java.util.zip.ZipEntry("other.txt"));
                z.write(1);
                z.closeEntry();
            }
            assertThrows(IllegalArgumentException.class, () -> service.convertDocxToPdf(o.toByteArray()));
        }

        @Test
        @DisplayName("Cache hit trả PDF đã lưu")
        void cacheHit() throws Exception {
            byte[] cached = {1, 2, 3};
            when(jdbc.query(anyString(), any(RowMapper.class), any(Object.class))).thenReturn(List.of(cached));
            assertArrayEquals(cached, service.convertDocxToPdf(smallDocx()));
            verify(jdbc, never()).update(anyString(), any(Object[].class));
        }

        @Test
        @DisplayName("Cache miss: chuyển đổi và lưu cache")
        void cacheMiss() throws Exception {
            when(jdbc.query(anyString(), any(RowMapper.class), any(Object.class))).thenReturn(List.of());
            byte[] pdf = service.convertDocxToPdf(smallDocx());
            assertEquals("%PDF", new String(pdf, 0, 4));
            verify(jdbc).update(contains("document_pdf_cache"), any(Object[].class));
        }
    }
}
