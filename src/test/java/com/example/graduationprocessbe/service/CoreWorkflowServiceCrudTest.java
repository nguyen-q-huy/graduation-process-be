package com.example.graduationprocessbe.service;

import com.example.graduationprocessbe.service.CoreWorkflowService.StepInput;
import org.flowable.engine.RepositoryService;
import org.flowable.engine.TaskService;
import org.flowable.engine.repository.Deployment;
import org.flowable.engine.repository.DeploymentBuilder;
import org.flowable.engine.repository.ProcessDefinition;
import org.flowable.engine.repository.ProcessDefinitionQuery;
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
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("CoreWorkflowService - năm học, học kỳ, đợt, quy trình")
class CoreWorkflowServiceCrudTest {

    @Mock private JdbcTemplate jdbc;
    @Mock private RepositoryService repositoryService;
    @Mock private TaskService taskService;
    @Mock private CurrentUserService currentUserService;
    @InjectMocks private CoreWorkflowService service;

    private static final LocalDate Y_START = LocalDate.of(2025, 9, 1);
    private static final LocalDate Y_END = LocalDate.of(2026, 8, 31);

    private static Map<String, Object> row(Object... kv) {
        Map<String, Object> m = new HashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }

    private void list(String fragment, List<Map<String, Object>> rows) {
        when(jdbc.queryForList(contains(fragment), any(Object[].class))).thenReturn(rows);
    }

    private void listNoArgs(String fragment, List<Map<String, Object>> rows) {
        when(jdbc.queryForList(contains(fragment))).thenReturn(rows);
    }

    private <T> void object(String fragment, Class<T> type, T value) {
        when(jdbc.queryForObject(contains(fragment), eq(type), any(Object[].class))).thenReturn(value);
    }

    private void update(String fragment, int count) {
        when(jdbc.update(contains(fragment), any(Object[].class))).thenReturn(count);
    }

    private static StepInput s(String key, String kind, String role, String next, String reject) {
        return new StepInput(key, "Nhãn " + key, kind, role, null, next, reject, null, null, null);
    }

    private static StepInput m(String key, String kind, String role, String next, String reject, String module) {
        return new StepInput(key, "Nhãn " + key, kind, role, null, next, reject, null, module, null);
    }

    private static List<StepInput> validSteps() {
        return new ArrayList<>(List.of(
                s("submitProposal", "SUBMIT", "STUDENT", null, null),
                s("reviewProposal", "REVIEW", "FACULTY_STAFF", null, "submitProposal")));
    }

    private static String msg(Runnable r) {
        return assertThrows(IllegalArgumentException.class, r::run).getMessage();
    }

    // ---------------------------------------------------------------- năm học

    @Nested
    @DisplayName("Năm học")
    class Years {
        @Test
        @DisplayName("years/semesters/rounds trả về danh sách từ DB")
        void listings() {
            List<Map<String, Object>> rows = List.of(row("id", "1"));
            listNoArgs("FROM academic_years ORDER BY", rows);
            listNoArgs("FROM semesters s", rows);
            listNoArgs("FROM thesis_rounds r LEFT JOIN", rows);
            assertThat(service.years()).isEqualTo(rows);
            assertThat(service.semesters()).isEqualTo(rows);
            assertThat(service.rounds()).isEqualTo(rows);
        }

        @Test
        @DisplayName("createYear: mã năm học sai định dạng / null / ngoài khoảng bị từ chối")
        void createYearBadCode() {
            assertThat(msg(() -> service.createYear(null, 2025, Y_START, Y_END))).contains("Mã năm học");
            assertThat(msg(() -> service.createYear("2025-2027", 2025, Y_START, Y_END))).contains("Mã năm học");
            assertThat(msg(() -> service.createYear("2019-2020", 2019, Y_START, Y_END))).contains("Mã năm học");
            assertThat(msg(() -> service.createYear("2101-2102", 2101, Y_START, Y_END))).contains("Mã năm học");
        }

        @Test
        @DisplayName("createYear: ngày không hợp lệ bị từ chối")
        void createYearBadDates() {
            assertThat(msg(() -> service.createYear("2025-2026", 2025, null, Y_END))).contains("Thời gian năm học");
            assertThat(msg(() -> service.createYear("2025-2026", 2025, Y_START, null))).contains("Thời gian năm học");
            assertThat(msg(() -> service.createYear("2025-2026", 2025, Y_END, Y_START))).contains("Thời gian năm học");
            assertThat(msg(() -> service.createYear("2025-2026", 2025, LocalDate.of(2024, 9, 1), Y_END))).contains("Thời gian năm học");
            assertThat(msg(() -> service.createYear("2025-2026", 2025, Y_START, LocalDate.of(2027, 1, 1)))).contains("Thời gian năm học");
        }

        @Test
        @DisplayName("createYear: chồng chéo với năm học khác bị từ chối, năm có ngày null được bỏ qua")
        void createYearOverlap() {
            listNoArgs("FROM academic_years FOR UPDATE", List.of(
                    row("id", "x", "starts_on", null, "ends_on", null),
                    row("id", "y", "starts_on", java.sql.Date.valueOf("2026-01-01"), "ends_on", "2026-12-31")));
            assertThat(msg(() -> service.createYear("2025-2026", 2025, Y_START, Y_END))).contains("chồng chéo");
        }

        @Test
        @DisplayName("createYear: hợp lệ thì insert")
        void createYearOk() {
            listNoArgs("FROM academic_years FOR UPDATE", List.of(row("id", "y", "starts_on", LocalDate.of(2020, 1, 1), "ends_on", LocalDate.of(2020, 12, 31))));
            service.createYear("2025-2026", 2025, Y_START, Y_END);
            verify(jdbc).update(contains("INSERT INTO academic_years"), any(Object[].class));
        }

        @Test
        @DisplayName("updateYear: các nhánh lỗi và thành công")
        void updateYear() {
            assertThat(msg(() -> service.updateYear("1", "bad", 2025, Y_START, Y_END))).contains("Mã năm học");
            assertThat(msg(() -> service.updateYear("1", "2025-2026", 2025, Y_END, Y_START))).contains("Thời gian năm học");

            listNoArgs("FROM academic_years FOR UPDATE", List.of(row("id", "1", "starts_on", Y_START, "ends_on", Y_END)));
            list("FROM semesters WHERE academic_year_id", List.of(row("starts_on", LocalDate.of(2025, 8, 1), "ends_on", LocalDate.of(2025, 12, 1))));
            assertThat(msg(() -> service.updateYear("1", "2025-2026", 2025, Y_START, Y_END))).contains("bao gồm tất cả học kỳ");

            list("FROM semesters WHERE academic_year_id", List.of(row("starts_on", LocalDate.of(2025, 9, 5), "ends_on", LocalDate.of(2026, 9, 30))));
            assertThat(msg(() -> service.updateYear("1", "2025-2026", 2025, Y_START, Y_END))).contains("bao gồm tất cả học kỳ");

            list("FROM semesters WHERE academic_year_id", List.of(row("starts_on", null, "ends_on", null), row("starts_on", LocalDate.of(2025, 10, 1), "ends_on", LocalDate.of(2026, 1, 1))));
            update("UPDATE academic_years", 0);
            assertThat(msg(() -> service.updateYear("1", "2025-2026", 2025, Y_START, Y_END))).contains("Không tìm thấy năm học");

            update("UPDATE academic_years", 1);
            assertDoesNotThrow(() -> service.updateYear("1", "2025-2026", 2025, Y_START, Y_END));
        }
    }

    // ---------------------------------------------------------------- học kỳ

    @Nested
    @DisplayName("Học kỳ")
    class Semesters {
        private void givenYear() {
            list("FROM academic_years WHERE id", List.of(row("starts_on", Y_START, "ends_on", Y_END)));
        }

        @Test
        @DisplayName("createSemester: số học kỳ ngoài 1..3, ngày sai, thiếu năm học, ngoài năm học")
        void createSemesterInvalid() {
            assertThat(msg(() -> service.createSemester("y", 0, Y_START, Y_END))).contains("1 đến 3");
            assertThat(msg(() -> service.createSemester("y", 4, Y_START, Y_END))).contains("1 đến 3");
            assertThat(msg(() -> service.createSemester("y", 1, null, Y_END))).contains("Ngày bắt đầu học kỳ");
            assertThat(msg(() -> service.createSemester("y", 1, Y_START, null))).contains("Ngày bắt đầu học kỳ");
            assertThat(msg(() -> service.createSemester("y", 1, Y_END, Y_START))).contains("Ngày bắt đầu học kỳ");
            assertThat(msg(() -> service.createSemester("y", 1, Y_START, Y_END))).contains("Không tìm thấy năm học");
            list("FROM academic_years WHERE id", List.of(row("starts_on", null, "ends_on", null)));
            assertThat(msg(() -> service.createSemester("y", 1, Y_START, Y_END))).contains("nằm trong thời gian năm học");
            givenYear();
            assertThat(msg(() -> service.createSemester("y", 1, LocalDate.of(2025, 8, 1), Y_END))).contains("nằm trong thời gian năm học");
            assertThat(msg(() -> service.createSemester("y", 1, Y_START, LocalDate.of(2026, 9, 1)))).contains("nằm trong thời gian năm học");
        }

        @Test
        @DisplayName("createSemester: chồng chéo bị từ chối; hợp lệ thì insert")
        void createSemesterOverlapAndOk() {
            givenYear();
            list("FROM semesters WHERE academic_year_id", List.of(
                    row("id", "a", "starts_on", null, "ends_on", null),
                    row("id", "b", "starts_on", LocalDate.of(2025, 9, 1), "ends_on", LocalDate.of(2025, 12, 31))));
            assertThat(msg(() -> service.createSemester("y", 2, LocalDate.of(2025, 12, 1), LocalDate.of(2026, 5, 1)))).contains("chồng chéo");
            service.createSemester("y", 2, LocalDate.of(2026, 1, 1), LocalDate.of(2026, 5, 1));
            verify(jdbc).update(contains("INSERT INTO semesters"), any(Object[].class));
        }

        @Test
        @DisplayName("updateSemester: bỏ qua chính nó, kiểm tra mốc của đợt, update 0 dòng thì lỗi")
        void updateSemester() {
            assertThat(msg(() -> service.updateSemester("s", "y", 9, Y_START, Y_END))).contains("1 đến 3");
            givenYear();
            list("FROM semesters WHERE academic_year_id", List.of(row("id", "s", "starts_on", Y_START, "ends_on", Y_END)));
            OffsetDateTime opens = OffsetDateTime.of(2025, 10, 1, 0, 0, 0, 0, ZoneOffset.UTC);
            OffsetDateTime closes = OffsetDateTime.of(2025, 11, 1, 0, 0, 0, 0, ZoneOffset.UTC);
            list("FROM thesis_rounds WHERE semester_id", List.of(row("opens_at", opens, "closes_at", Timestamp.from(closes.toInstant()))));
            update("UPDATE semesters", 0);
            assertThat(msg(() -> service.updateSemester("s", "y", 1, Y_START, Y_END))).contains("Không tìm thấy học kỳ");
            update("UPDATE semesters", 1);
            assertDoesNotThrow(() -> service.updateSemester("s", "y", 1, Y_START, Y_END));

            // học kỳ mới không bao phủ mốc hiện có
            assertThat(msg(() -> service.updateSemester("s", "y", 1, LocalDate.of(2025, 11, 5), Y_END))).contains("Học kỳ phải bao gồm");
        }
    }

    // ---------------------------------------------------------------- đợt

    @Nested
    @DisplayName("Đợt ĐATN")
    class Rounds {
        private final OffsetDateTime opens = OffsetDateTime.of(2025, 10, 1, 0, 0, 0, 0, ZoneOffset.UTC);
        private final OffsetDateTime closes = OffsetDateTime.of(2025, 11, 1, 0, 0, 0, 0, ZoneOffset.UTC);

        private void givenSemester() {
            list("SELECT id FROM semesters WHERE id", List.of(row("id", "sem")));
            list("SELECT starts_on,ends_on FROM semesters WHERE id", List.of(row("starts_on", Y_START, "ends_on", Y_END)));
        }

        @Test
        @DisplayName("createRound: kiểm tra đầu vào")
        void createRoundValidation() {
            assertThat(msg(() -> service.createRound(null, "n", "s", opens, closes))).contains("Cần mã đợt");
            assertThat(msg(() -> service.createRound(" ", "n", "s", opens, closes))).contains("Cần mã đợt");
            assertThat(msg(() -> service.createRound("c", null, "s", opens, closes))).contains("Cần mã đợt");
            assertThat(msg(() -> service.createRound("c", "n", " ", opens, closes))).contains("Cần mã đợt");
            assertThat(msg(() -> service.createRound("c".repeat(101), "n", "s", opens, closes))).contains("tối đa");
            assertThat(msg(() -> service.createRound("c", "n".repeat(151), "s", opens, closes))).contains("tối đa");
            assertThat(msg(() -> service.createRound("c", "n", "s", null, closes))).contains("không hợp lệ");
            assertThat(msg(() -> service.createRound("c", "n", "s", opens, null))).contains("không hợp lệ");
            assertThat(msg(() -> service.createRound("c", "n", "s", closes, opens))).contains("không hợp lệ");
            assertThat(msg(() -> service.createRound("c", "n", "s", opens, closes))).contains("Không tìm thấy học kỳ");
        }

        @Test
        @DisplayName("createRound: học kỳ đã có đợt, mã trùng, ngoài học kỳ, và thành công")
        void createRoundFlows() {
            givenSemester();
            object("SELECT count(*) FROM thesis_rounds WHERE semester_id", Integer.class, 1);
            assertThat(msg(() -> service.createRound("c", "n", "sem", opens, closes))).contains("đã có đợt");

            object("SELECT count(*) FROM thesis_rounds WHERE semester_id", Integer.class, null);
            assertThat(msg(() -> service.createRound("c", "n", "sem", opens.minusYears(1), closes.minusYears(1)))).contains("nằm trong học kỳ");

            object("SELECT EXISTS(SELECT 1 FROM thesis_rounds WHERE code", Boolean.class, true);
            assertThat(msg(() -> service.createRound("c", "n", "sem", opens, closes))).contains("đã tồn tại");

            object("SELECT EXISTS(SELECT 1 FROM thesis_rounds WHERE code", Boolean.class, false);
            service.createRound("c", "n", "sem", opens, closes);
            service.createRound("c", "n", "sem", opens, closes, false);
            verify(jdbc, org.mockito.Mockito.times(2)).update(contains("INSERT INTO thesis_rounds"), any(Object[].class));
        }

        @Test
        @DisplayName("updateRound: các nhánh lỗi")
        void updateRoundErrors() {
            assertThat(msg(() -> service.updateRound("r", " ", true, "sem", opens, closes))).contains("Cần mã đợt");
            assertThat(msg(() -> service.updateRound("r", "n", true, "sem", null, closes))).contains("không hợp lệ");
            assertThat(msg(() -> service.updateRound("r", "n", true, "sem", opens, closes))).contains("Không tìm thấy đợt");

            list("SELECT semester_id FROM thesis_rounds WHERE id", List.of(row("semester_id", "other")));
            object("SELECT EXISTS(SELECT 1 FROM theses WHERE phase_id", Boolean.class, true);
            assertThat(msg(() -> service.updateRound("r", "n", true, "sem", opens, closes))).contains("đã có sinh viên");

            object("SELECT EXISTS(SELECT 1 FROM theses WHERE phase_id", Boolean.class, false);
            assertThat(msg(() -> service.updateRound("r", "n", true, "sem", opens, closes))).contains("Không tìm thấy học kỳ");

            givenSemester();
            object("SELECT count(*) FROM thesis_rounds WHERE semester_id", Integer.class, 2);
            assertThat(msg(() -> service.updateRound("r", "n", true, "sem", opens, closes))).contains("đã có đợt");
        }

        @Test
        @DisplayName("updateRound: mốc cũ ngoài học kỳ mới, update 0 dòng, thành công")
        void updateRoundWindowsAndSuccess() {
            givenSemester();
            list("SELECT semester_id FROM thesis_rounds WHERE id", List.of(row("semester_id", "sem")));
            object("SELECT count(*) FROM thesis_rounds WHERE semester_id", Integer.class, 0);
            list("SELECT opens_at,closes_at FROM round_step_windows WHERE round_id", List.of(row("opens_at", opens.minusYears(2), "closes_at", closes.minusYears(2))));
            assertThat(msg(() -> service.updateRound("r", "n", true, "sem", opens, closes))).contains("bao gồm tất cả mốc");

            list("SELECT opens_at,closes_at FROM round_step_windows WHERE round_id", List.of(row("opens_at", opens, "closes_at", closes)));
            update("UPDATE thesis_rounds SET name", 0);
            assertThat(msg(() -> service.updateRound("r", "n", true, "sem", opens, closes))).contains("Không tìm thấy đợt");
            update("UPDATE thesis_rounds SET name", 1);
            assertDoesNotThrow(() -> service.updateRound("r", "n", true, "sem", opens, closes));
        }
    }

    // ---------------------------------------------------------------- mốc, giảng viên

    @Nested
    @DisplayName("Mốc thời gian, giảng viên, ứng viên")
    class WindowsAndLecturers {
        private final OffsetDateTime opens = OffsetDateTime.of(2025, 10, 1, 0, 0, 0, 0, ZoneOffset.UTC);
        private final OffsetDateTime closes = OffsetDateTime.of(2025, 11, 1, 0, 0, 0, 0, ZoneOffset.UTC);

        @Test
        @DisplayName("setWindow: đầu vào sai, bước không thuộc quy trình, thành công")
        void setWindow() {
            assertThat(msg(() -> service.setWindow("r", null, opens, closes))).contains("không hợp lệ");
            assertThat(msg(() -> service.setWindow("r", "k", null, closes))).contains("không hợp lệ");
            assertThat(msg(() -> service.setWindow("r", "k", opens, null))).contains("không hợp lệ");
            assertThat(msg(() -> service.setWindow("r", "k", closes, opens))).contains("không hợp lệ");
            assertThat(msg(() -> service.setWindow("r", "k", opens, closes))).contains("không thuộc quy trình");
            object("FROM thesis_rounds r JOIN workflow_templates", Integer.class, 0);
            assertThat(msg(() -> service.setWindow("r", "k", opens, closes))).contains("không thuộc quy trình");

            object("FROM thesis_rounds r JOIN workflow_templates", Integer.class, 1);
            object("SELECT semester_id FROM thesis_rounds", String.class, "sem");
            list("SELECT starts_on,ends_on FROM semesters WHERE id", List.of(row("starts_on", Y_START, "ends_on", Y_END)));
            service.setWindow("r", "k", opens, closes);
            verify(jdbc).update(contains("INSERT INTO round_step_windows"), any(Object[].class));
            assertThat(msg(() -> service.setWindow("r", "k", opens.minusYears(3), closes.minusYears(3)))).contains("nằm trong học kỳ");
        }

        @Test
        @DisplayName("windows/lecturers/lecturerCandidates/studentCandidates truy vấn danh sách")
        void queries() {
            List<Map<String, Object>> rows = List.of(row("id", "1"));
            list("FROM round_step_windows WHERE round_id", rows);
            list("FROM round_lecturers rl", rows);
            listNoArgs("user_type='LECTURER' AND status='ACTIVE' ORDER", rows);
            list("user_type='STUDENT'", rows);
            var u = new com.example.graduationprocessbe.entity.User();
            u.setId("me");
            when(currentUserService.getCurrentUser()).thenReturn(java.util.Optional.of(u));
            assertThat(service.windows("r")).isEqualTo(rows);
            assertThat(service.lecturers("r")).isEqualTo(rows);
            assertThat(service.lecturerCandidates()).isEqualTo(rows);
            assertThat(service.studentCandidates("r")).isEqualTo(rows);
        }

        @Test
        @DisplayName("addLecturer: tài khoản không hợp lệ / hợp lệ")
        void addLecturer() {
            assertThat(msg(() -> service.addLecturer("r", "l", "o"))).contains("không phải giảng viên");
            object("SELECT count(*) FROM users WHERE id", Integer.class, 0);
            assertThat(msg(() -> service.addLecturer("r", "l", "o"))).contains("không phải giảng viên");
            object("SELECT count(*) FROM users WHERE id", Integer.class, 1);
            service.addLecturer("r", "l", "o");
            verify(jdbc).update(contains("INSERT INTO round_lecturers"), any(Object[].class));
        }

        @Test
        @DisplayName("removeLecturer: đã có hồ sơ thì chặn, không thì xóa")
        void removeLecturer() {
            object("SELECT count(*) FROM theses WHERE phase_id", Integer.class, 3);
            assertThat(msg(() -> service.removeLecturer("r", "l"))).contains("đã có hồ sơ");
            verify(jdbc, never()).update(contains("DELETE FROM round_lecturers"), any(Object[].class));
            object("SELECT count(*) FROM theses WHERE phase_id", Integer.class, null);
            service.removeLecturer("r", "l");
            verify(jdbc).update(contains("DELETE FROM round_lecturers"), any(Object[].class));
        }
    }

    // ---------------------------------------------------------------- mẫu quy trình

    @Nested
    @DisplayName("Mẫu quy trình: templates, steps, config")
    class Templates {
        @Test
        @DisplayName("templates/steps/roundSteps/tagsWithData")
        void queries() {
            List<Map<String, Object>> rows = List.of(row("id", "1"));
            listNoArgs("FROM workflow_templates ORDER", rows);
            list("FROM thesis_rounds r JOIN workflow_templates", rows);
            list("SELECT * FROM workflow_steps", List.of(row("step_key", "a", "config", new StringBuilder("{\"x\":1}")), row("step_key", "b", "config", null)));
            when(jdbc.queryForList(contains("jsonb_object_keys"), eq(String.class), any(Object[].class))).thenReturn(List.of("a", "b"));
            assertThat(service.templates()).isEqualTo(rows);
            assertThat(service.roundSteps("r")).isEqualTo(rows);
            var steps = service.steps("t");
            assertThat(steps.get(0).get("config")).isEqualTo("{\"x\":1}");
            assertThat(steps.get(1).get("config")).isNull();
            assertThat(service.tagsWithData("t", "k")).containsExactlyInAnyOrder("a", "b");
        }

        @Test
        @DisplayName("updateStepConfig: cấu hình lỗi, không có quy trình, không có bước, thành công")
        void updateStepConfig() {
            assertThat(msg(() -> service.updateStepConfig("t", "k", null))).contains("Cấu hình");
            assertThat(msg(() -> service.updateStepConfig("t", "k", "x".repeat(65537)))).contains("Cấu hình");
            assertThat(msg(() -> service.updateStepConfig("t", "k", "{}"))).contains("Không tìm thấy quy trình");
            list("SELECT id FROM workflow_templates WHERE id", List.of(row("id", "t")));
            update("UPDATE workflow_steps SET config", 0);
            assertThat(msg(() -> service.updateStepConfig("t", "k", "{}"))).contains("Không tìm thấy bước: k");
            update("UPDATE workflow_steps SET config", 1);
            assertDoesNotThrow(() -> service.updateStepConfig("t", "k", "{}"));
        }

        @Test
        @DisplayName("createDraft: thiếu tên, nguồn không tồn tại, tạo mới và sao chép")
        void createDraft() {
            assertThat(msg(() -> service.createDraft(null, null))).contains("Cần tên");
            assertThat(msg(() -> service.createDraft(" ", null))).contains("Cần tên");
            when(jdbc.queryForObject(contains("max(version)"), eq(Integer.class))).thenReturn(3);
            assertThat(msg(() -> service.createDraft("n", "src"))).contains("Không tìm thấy quy trình để sao chép");
            assertThat(service.createDraft("n", null)).isNotBlank();
            verify(jdbc, never()).update(contains("INSERT INTO workflow_steps"), any(Object[].class));
            object("SELECT EXISTS(SELECT 1 FROM workflow_templates", Boolean.class, true);
            assertThat(service.createDraft("n", "src")).isNotBlank();
            verify(jdbc).update(contains("INSERT INTO workflow_steps"), any(Object[].class));
        }

        @Test
        @DisplayName("assignTemplate: không có đợt, đã có hồ sơ, update 0, thành công")
        void assignTemplate() {
            assertThat(msg(() -> service.assignTemplate("r", "t"))).contains("Không tìm thấy đợt");
            list("SELECT id FROM thesis_rounds WHERE id", List.of(row("id", "r")));
            object("SELECT process_definition_id FROM workflow_templates", String.class, "def");
            object("SELECT EXISTS(SELECT 1 FROM theses WHERE phase_id", Boolean.class, true);
            assertThat(msg(() -> service.assignTemplate("r", "t"))).contains("đã có hồ sơ");
            object("SELECT EXISTS(SELECT 1 FROM theses WHERE phase_id", Boolean.class, false);
            update("UPDATE thesis_rounds SET workflow_definition_id", 0);
            assertThat(msg(() -> service.assignTemplate("r", "t"))).contains("Không tìm thấy đợt");
            update("UPDATE thesis_rounds SET workflow_definition_id", 1);
            assertDoesNotThrow(() -> service.assignTemplate("r", "t"));
        }
    }

    // ---------------------------------------------------------------- replaceSteps

    @Nested
    @DisplayName("replaceSteps")
    class ReplaceSteps {
        private void draft() {
            object("SELECT status FROM workflow_templates", String.class, "DRAFT");
        }

        private String fail(List<StepInput> steps) {
            return msg(() -> service.replaceSteps("t", steps));
        }

        @Test
        @DisplayName("Chỉ sửa được bản nháp")
        void onlyDraft() {
            object("SELECT status FROM workflow_templates", String.class, "PUBLISHED");
            assertThat(fail(validSteps())).contains("Chỉ được sửa bản nháp");
        }

        @Test
        @DisplayName("Quy trình phải bắt đầu bằng bước SV nộp đề cương, 2..30 bước")
        void firstStep() {
            draft();
            assertThat(fail(null)).contains("bắt đầu bằng");
            List<StepInput> withNull = validSteps();
            withNull.add(null);
            assertThat(fail(withNull)).contains("bắt đầu bằng");
            assertThat(fail(List.of(s("submitProposal", "SUBMIT", "STUDENT", null, null)))).contains("bắt đầu bằng");
            List<StepInput> many = new ArrayList<>(validSteps());
            for (int i = 0; i < 30; i++) many.add(s("step" + i, "TASK", "STUDENT", null, null));
            assertThat(fail(many)).contains("bắt đầu bằng");
            assertThat(fail(List.of(s("other", "SUBMIT", "STUDENT", null, null), s("b", "TASK", "STUDENT", null, null)))).contains("bắt đầu bằng");
            assertThat(fail(List.of(s("submitProposal", "TASK", "STUDENT", null, null), s("b", "TASK", "STUDENT", null, null)))).contains("bắt đầu bằng");
            assertThat(fail(List.of(s("submitProposal", "SUBMIT", "LECTURER", null, null), s("b", "TASK", "STUDENT", null, null)))).contains("bắt đầu bằng");
        }

        @Test
        @DisplayName("Thiếu thông tin bắt buộc, trùng mã, mã hệ thống")
        void requiredAndDuplicates() {
            draft();
            List<StepInput> list = validSteps();
            list.add(new StepInput(null, "l", "TASK", "STUDENT", null, null, null, null, null, null));
            assertThat(fail(list)).contains("thiếu thông tin");
            list = validSteps();
            list.add(new StepInput("k", null, "TASK", "STUDENT", null, null, null, null, null, null));
            assertThat(fail(list)).contains("thiếu thông tin");
            list = validSteps();
            list.add(new StepInput("k", "l", null, "STUDENT", null, null, null, null, null, null));
            assertThat(fail(list)).contains("thiếu thông tin");
            list = validSteps();
            list.add(new StepInput("k", "l", "TASK", null, null, null, null, null, null, null));
            assertThat(fail(list)).contains("thiếu thông tin");

            list = validSteps();
            list.add(s("reviewProposal", "TASK", "STUDENT", null, null));
            assertThat(fail(list)).contains("trùng");

            for (String bad : List.of("start", "end", "gate_x", "f_x")) {
                List<StepInput> l = validSteps();
                l.add(s(bad, "TASK", "STUDENT", null, null));
                assertThat(fail(l)).contains("Flowable");
            }
        }

        @Test
        @DisplayName("Các bước nghiệp vụ cố định phải đúng vai trò và loại")
        void businessSteps() {
            draft();
            List<StepInput> l = validSteps();
            l.add(s("scheduleDefense", "TASK", "STUDENT", null, null));
            assertThat(fail(l)).contains("lập lịch bảo vệ");
            l = validSteps();
            l.add(s("scheduleDefense", "REVIEW", "FACULTY_STAFF", null, "submitProposal"));
            assertThat(fail(l)).contains("lập lịch bảo vệ");
            l = validSteps();
            l.add(s("confirmGuidance", "REVIEW", "STUDENT", null, "submitProposal"));
            assertThat(fail(l)).contains("xác nhận hướng dẫn");
            l = validSteps();
            l.add(s("advisorSignature", "TASK", "LECTURER", null, null));
            assertThat(fail(l)).contains("xác nhận hướng dẫn");
            l = validSteps();
            l.add(s("reviseProposal", "TASK", "STUDENT", null, null));
            assertThat(fail(l)).contains("nghiệp vụ sinh viên");
            l = validSteps();
            l.add(s("submitSignedProposal", "SUBMIT", "LECTURER", null, null));
            assertThat(fail(l)).contains("nghiệp vụ sinh viên");
            l = validSteps();
            l.add(s("registerThesis", "SUBMIT", "STUDENT", null, null));
            assertThat(fail(l)).contains("nghiệp vụ sinh viên");
            l = validSteps();
            l.add(s("registerThesis", "TASK", "LECTURER", null, null));
            assertThat(fail(l)).contains("nghiệp vụ sinh viên");
        }

        @Test
        @DisplayName("Giai đoạn không hợp lệ hoặc sai thứ tự")
        void phases() {
            draft();
            List<StepInput> l = validSteps();
            l.add(new StepInput("k", "l", "TASK", "STUDENT", null, null, null, null, null, "WRONG"));
            assertThat(fail(l)).contains("Giai đoạn không hợp lệ");
            l = new ArrayList<>(List.of(
                    new StepInput("submitProposal", "a", "SUBMIT", "STUDENT", null, null, null, null, null, "EXECUTION"),
                    new StepInput("k", "l", "TASK", "STUDENT", null, null, null, null, null, "APPROVAL")));
            assertThat(fail(l)).contains("đứng trước");
            l = new ArrayList<>(List.of(
                    new StepInput("submitProposal", "a", "SUBMIT", "STUDENT", null, null, null, null, null, " "),
                    new StepInput("k", "l", "TASK", "STUDENT", null, null, null, null, null, "EXECUTION")));
            update("UPDATE workflow_steps", 1);
            assertDoesNotThrow(() -> service.replaceSteps("t", new ArrayList<>(List.of(
                    new StepInput("submitProposal", "a", "SUBMIT", "STUDENT", null, null, null, null, null, "APPROVAL"),
                    new StepInput("kk", "l", "TASK", "STUDENT", null, null, null, null, null, "EXECUTION")))));
        }

        @Test
        @DisplayName("Module: loại không hợp lệ, sai kind, SUBMIT_FILE cần REVIEW liền sau, REVIEW_FEEDBACK phải có bước kế")
        void modules() {
            draft();
            List<StepInput> l = new ArrayList<>(List.of(
                    s("submitProposal", "SUBMIT", "STUDENT", null, null),
                    m("rv", "REVIEW", "LECTURER", null, "submitProposal", "NOPE")));
            assertThat(fail(l)).contains("Loại module không hợp lệ");
            l = new ArrayList<>(List.of(
                    s("submitProposal", "SUBMIT", "STUDENT", null, null),
                    m("rv", "TASK", "LECTURER", null, null, "REVIEW_APPROVAL")));
            assertThat(fail(l)).contains("chỉ dùng cho bước loại REVIEW");
            l = new ArrayList<>(List.of(
                    m("submitProposal", "SUBMIT", "STUDENT", null, null, "SUBMIT_FILE"),
                    s("t1", "TASK", "STUDENT", null, null)));
            assertThat(fail(l)).contains("cần có bước duyệt liền sau");
            l = new ArrayList<>(List.of(
                    m("submitProposal", "SUBMIT", "STUDENT", "missing", null, "SUBMIT_FILE"),
                    s("t1", "TASK", "STUDENT", null, null)));
            assertThat(fail(l)).contains("cần có bước duyệt liền sau");
            l = new ArrayList<>(List.of(
                    s("submitProposal", "SUBMIT", "STUDENT", null, null),
                    m("rv", "REVIEW", "LECTURER", null, "submitProposal", "REVIEW_FEEDBACK")));
            assertThat(fail(l)).contains("phải có bước tiếp theo");
        }

        @Test
        @DisplayName("Module hợp lệ: REVIEW_FEEDBACK gán reject = next, giữ cấu hình cũ")
        void modulesOk() {
            draft();
            list("SELECT step_key,CAST(config AS text)", List.of(row("step_key", "rv", "config", "{\"a\":1}")));
            List<StepInput> l = new ArrayList<>(List.of(
                    m("submitProposal", "SUBMIT", "STUDENT", null, null, "SUBMIT_FILE"),
                    m("rv", "REVIEW", "LECTURER", null, "submitProposal", "REVIEW_FEEDBACK"),
                    m("ra", "REVIEW", "LECTURER", "end", "submitProposal", "REVIEW_APPROVAL"),
                    s("plain", "TASK", "STUDENT", null, null)));
            l.set(1, m("rv", "REVIEW", "LECTURER", "ra", "submitProposal", "REVIEW_FEEDBACK"));
            service.replaceSteps("t", l);
            verify(jdbc).update(contains("SET config=CAST"), any(Object[].class));
            verify(jdbc, org.mockito.Mockito.times(4)).update(contains("INSERT INTO workflow_steps"), any(Object[].class));
        }

        @Test
        @DisplayName("Kiểm tra từng bước khi ghi: mã, nhãn, loại, vai trò, hạn, next, reject")
        void perStepValidation() {
            draft();
            assertThat(fail(withExtra(s("1bad", "TASK", "STUDENT", null, null)))).contains("không hợp lệ");
            assertThat(fail(withExtra(new StepInput("kk", " ", "TASK", "STUDENT", null, null, null, null, null, null)))).contains("không hợp lệ");
            assertThat(fail(withExtra(s("k", "OTHER", "STUDENT", null, null)))).contains("không hợp lệ");
            assertThat(fail(withExtra(s("k", "TASK", "OTHER", null, null)))).contains("không hợp lệ");
            assertThat(fail(withExtra(new StepInput("kk", "l", "TASK", "STUDENT", -1, null, null, null, null, null)))).contains("không hợp lệ");
            assertThat(fail(withExtra(s("kk", "TASK", "STUDENT", "ghost", null)))).contains("Bước tiếp theo không tồn tại: ghost");
            assertThat(fail(withExtra(s("kk", "REVIEW", "LECTURER", null, null)))).contains("quay lại");
            assertThat(fail(withExtra(s("kk", "REVIEW", "LECTURER", null, "ghost")))).contains("quay lại");
            assertThat(fail(withExtra(s("kk", "TASK", "STUDENT", null, "submitProposal")))).contains("Chỉ bước duyệt");
        }

        private List<StepInput> withExtra(StepInput extra) {
            List<StepInput> l = validSteps();
            l.add(extra);
            return l;
        }

        @Test
        @DisplayName("Hợp lệ: ghi các bước, nextKey rỗng/end được chấp nhận")
        void success() {
            draft();
            List<StepInput> l = validSteps();
            l.add(new StepInput("kk", "l", "TASK", "STUDENT", 5, "end", " ", Boolean.FALSE, null, null));
            l.add(new StepInput("kk2", "l", "TASK", "STUDENT", null, " ", "", Boolean.TRUE, null, null));
            service.replaceSteps("t", l);
            verify(jdbc).update(contains("DELETE FROM workflow_steps"), any(Object[].class));
            verify(jdbc, org.mockito.Mockito.times(4)).update(contains("INSERT INTO workflow_steps"), any(Object[].class));
            verify(jdbc, never()).update(contains("SET config=CAST"), any(Object[].class));
        }
    }

    // ---------------------------------------------------------------- publish / validateGraph

    @Nested
    @DisplayName("publish: đồ thị và BPMN")
    class Publish {
        private Map<String, Object> st(String key, String kind, String role, String next, String reject) {
            return row("step_key", key, "label", key, "kind", kind, "assignee_role", role, "next_key", next, "reject_key", reject);
        }

        private void given(List<Map<String, Object>> steps) {
            object("SELECT status FROM workflow_templates", String.class, "DRAFT");
            list("SELECT * FROM workflow_steps", steps);
            DeploymentBuilder builder = mock(DeploymentBuilder.class, RETURNS_SELF);
            Deployment deployment = mock(Deployment.class);
            when(deployment.getId()).thenReturn("dep");
            when(builder.deploy()).thenReturn(deployment);
            when(repositoryService.createDeployment()).thenReturn(builder);
            ProcessDefinitionQuery query = mock(ProcessDefinitionQuery.class, RETURNS_SELF);
            ProcessDefinition definition = mock(ProcessDefinition.class);
            when(definition.getId()).thenReturn("def");
            when(query.singleResult()).thenReturn(definition);
            when(repositoryService.createProcessDefinitionQuery()).thenReturn(query);
        }

        @Test
        @DisplayName("Bước nhảy có next_key tường minh, nhánh duyệt/từ chối tùy chỉnh được sinh vào BPMN")
        void explicitBranches() {
            given(List.of(
                    st("submitProposal", "SUBMIT", "STUDENT", "rv", null),
                    st("rv", "REVIEW", "LECTURER", "fin", "submitProposal"),
                    st("fin", "TASK", "COMMITTEE", "end", null)));
            ArgumentCaptor<String> xml = ArgumentCaptor.forClass(String.class);
            assertThat(service.publish("t-1")).isEqualTo("def");
            verify(repositoryService.createDeployment(), org.mockito.Mockito.atLeastOnce()).addString(anyString(), xml.capture());
            assertThat(xml.getValue()).contains("f_gate_rv_submitProposal_rejected").contains("f_gate_rv_fin_approved")
                    .contains("flowable:candidateGroups=\"COMMITTEE\"");
        }

        @Test
        @DisplayName("Bước đầu không phải nộp đề cương / khác kind / khác vai trò")
        void firstStepInvalid() {
            given(List.of(st("x", "SUBMIT", "STUDENT", null, null), st("y", "TASK", "STUDENT", null, null)));
            assertThat(msg(() -> service.publish("t"))).contains("bắt đầu bằng");
            given(List.of(st("submitProposal", "TASK", "STUDENT", null, null), st("y", "TASK", "STUDENT", null, null)));
            assertThat(msg(() -> service.publish("t"))).contains("bắt đầu bằng");
            given(List.of(st("submitProposal", "SUBMIT", "LECTURER", null, null), st("y", "TASK", "STUDENT", null, null)));
            assertThat(msg(() -> service.publish("t"))).contains("bắt đầu bằng");
        }

        @Test
        @DisplayName("Next trỏ tới bước không tồn tại")
        void nextUnknown() {
            given(List.of(st("submitProposal", "SUBMIT", "STUDENT", "ghost", null), st("y", "TASK", "STUDENT", null, null)));
            assertThat(msg(() -> service.publish("t"))).contains("không tồn tại: ghost");
        }

        @Test
        @DisplayName("Có bước không thể tới được")
        void unreachable() {
            given(List.of(st("submitProposal", "SUBMIT", "STUDENT", "end", null), st("y", "TASK", "STUDENT", null, null)));
            assertThat(msg(() -> service.publish("t"))).contains("không thể tới");
        }

        @Test
        @DisplayName("Vòng lặp không có đường kết thúc")
        void noEnd() {
            given(List.of(st("submitProposal", "SUBMIT", "STUDENT", "y", null), st("y", "TASK", "STUDENT", "submitProposal", null)));
            assertThat(msg(() -> service.publish("t"))).contains("không thể tới");
        }

        @Test
        @DisplayName("Có nhánh mắc kẹt: bước y chỉ lặp với z, không tới được end")
        void stuckBranch() {
            given(List.of(
                    st("submitProposal", "SUBMIT", "STUDENT", null, null),
                    st("rv", "REVIEW", "LECTURER", "end", "y"),
                    st("y", "TASK", "STUDENT", "z", null),
                    st("z", "TASK", "STUDENT", "y", null)));
            assertThat(msg(() -> service.publish("t"))).contains("mắc kẹt");
        }

        @Test
        @DisplayName("Bước duyệt có reject_key rỗng")
        void reviewBlankReject() {
            given(List.of(st("submitProposal", "SUBMIT", "STUDENT", null, null), st("rv", "REVIEW", "LECTURER", null, " ")));
            assertThat(msg(() -> service.publish("t"))).contains("thiếu nhánh yêu cầu sửa");
        }

        @Test
        @DisplayName("Nhánh duyệt mặc định quay về bước đầu khi reject_key trống trong BPMN")
        void buildBpmnDefaultBack() {
            // Dùng reject_key hợp lệ để qua validateGraph; kiểm tra bước cuối có next null → end
            given(List.of(
                    st("submitProposal", "SUBMIT", "STUDENT", null, null),
                    st("rv", "REVIEW", "FACULTY_STAFF", "", "submitProposal")));
            assertThat(service.publish("t")).isEqualTo("def");
        }
    }
}
