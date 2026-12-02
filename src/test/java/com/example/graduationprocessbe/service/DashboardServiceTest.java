package com.example.graduationprocessbe.service;

import com.example.graduationprocessbe.entity.User;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.example.graduationprocessbe.service.FakeJdbc.row;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

@DisplayName("DashboardService")
class DashboardServiceTest {
    FakeJdbc fake;
    AuditLogService audit;
    DashboardService service;

    static Timestamp ago(Duration d) { return Timestamp.from(Instant.now().minus(d)); }
    static Timestamp ahead(Duration d) { return Timestamp.from(Instant.now().plus(d)); }

    static User user(String id, String type) {
        User u = new User();
        u.setId(id);
        u.setUserType(type);
        return u;
    }

    static Map<String, Object> step(String key, String role, String kind) {
        return row("step_key", key, "label", "L-" + key, "kind", kind, "assignee_role", role);
    }

    static Map<String, Object> thesis(String id, String status, String task, String lecturer, Timestamp due, Timestamp since, Timestamp activity) {
        return row("id", id, "title", "T-" + id, "current_status", status, "process_instance_id", "pi-" + id, "lecturer_id", lecturer,
                "lecturer_name", lecturer == null ? null : "Name-" + lecturer, "round_id", "r1", "workflow_definition_id", null,
                "task_key", task, "due_at", due, "waiting_since", since, "last_activity", activity);
    }

    @BeforeEach
    void setUp() {
        fake = new FakeJdbc();
        audit = mock(AuditLogService.class);
        service = new DashboardService(fake.jdbc, audit);
        fake.on("FROM workflow_steps", List.of(
                step("submitProposal", "STUDENT", "SUBMIT"), step("advisorSignature", "LECTURER", "REVIEW"),
                step("reviseProposal", "STUDENT", "SUBMIT"), step("facultyApprove", "FACULTY", "REVIEW"),
                step("confirmGuidance", "LECTURER", "REVIEW"), step("submitFinal", "STUDENT", "SUBMIT")));
        fake.on("registration_opens_at", List.of(row("id", "r1")));
        fake.on("count(*) FROM thesis_rounds WHERE id", 1);
        fake.on("SELECT m.thesis_round_id", List.of("r1"));
        fake.on("SELECT t.phase_id", List.of("r1"));
        fake.on("LEFT JOIN theses t ON t.phase_id=r.id", List.of("r1"));
    }

    @Nested
    @DisplayName("Chọn đợt")
    class RoundResolution {
        @Test
        @DisplayName("Given roundId hợp lệ When dashboard Then dùng luôn đợt đó")
        void requestedValid() {
            var r = service.dashboard(user("s1", "STUDENT"), false, "rX");
            assertEquals("rX", r.get("roundId"));
            assertEquals("STUDENT", r.get("role"));
            assertNull(r.get("project"));
        }

        @Test
        @DisplayName("Given roundId không tồn tại và không có đợt gắn user Then roundId null")
        void requestedInvalidNoFallback() {
            fake.before("count(*) FROM thesis_rounds WHERE id", 0);
            fake.before("SELECT m.thesis_round_id", List.of());
            var r = service.dashboard(user("s1", "STUDENT"), false, "bad");
            assertNull(r.get("roundId"));
            assertFalse(r.containsKey("notifications"));
        }

        @Test
        @DisplayName("Given count null When requested blank Then rơi về truy vấn theo vai trò")
        void roleFallbacks() {
            fake.before("count(*) FROM thesis_rounds WHERE id", null);
            fake.before("SELECT m.thesis_round_id", List.of("rs"));
            fake.before("SELECT t.phase_id", List.of("rl"));
            fake.before("LEFT JOIN theses t ON t.phase_id=r.id", List.of("rf"));
            assertEquals("rs", service.dashboard(user("s", "STUDENT"), false, "x").get("roundId"));
            assertEquals("rl", service.dashboard(user("l", "LECTURER"), false, " ").get("roundId"));
            assertEquals("rf", service.dashboard(user("f", "LECTURER"), true, null).get("roundId"));
        }
    }

    @Nested
    @DisplayName("Khoa")
    class FacultyView {
        @Test
        @DisplayName("Given nhiều nhóm đủ loại rủi ro When faculty dashboard Then KPI, phân bố, deadline, nút thắt đúng")
        void facultyAggregates() {
            var rows = new ArrayList<Map<String, Object>>();
            rows.add(thesis("done", "COMPLETED", null, "L1", null, null, null));
            rows.add(thesis("nolec", "x", "submitProposal", null, null, null, null));
            rows.add(thesis("nolecDue", "x", "submitProposal", null, ahead(Duration.ofHours(10)), null, null));
            rows.add(thesis("over1", "x", "advisorSignature", "L1", ago(Duration.ofDays(3)), ago(Duration.ofDays(4)), ago(Duration.ofDays(1))));
            rows.add(thesis("over2", "x", "advisorSignature", "L1", ago(Duration.ofHours(2)), null, null));
            rows.add(thesis("soonStudent", "x", "submitProposal", "L2", ahead(Duration.ofHours(30)), null, ago(Duration.ofHours(1))));
            rows.add(thesis("soonLecturer", "x", "advisorSignature", "L2", ahead(Duration.ofHours(30)), ago(Duration.ofDays(5)), null));
            rows.add(thesis("faculty", "x", "facultyApprove", "L3", null, ago(Duration.ofDays(5)), null));
            rows.add(thesis("idle", "x", "reviseProposal", "L3", null, null, ago(Duration.ofDays(10))));
            rows.add(thesis("waitLec", "x", "confirmGuidance", "L3", null, ago(Duration.ofHours(1)), null));
            rows.add(thesis("noTask", "unknown", null, "L3", ahead(Duration.ofDays(1)), null, null));
            rows.add(thesis("noTaskOver", "unknown", null, "L3", ago(Duration.ofDays(1)), null, null));
            fake.on("tk.task_def_key_", rows);
            fake.on("FROM members m JOIN users u", List.of(row("thesis_id", "done", "id", "u1", "full_name", "A", "username", "a")));
            fake.on("round_step_windows", List.of(
                    row("step_key", "submitProposal", "closes_at", ago(Duration.ofDays(2))),
                    row("step_key", "reviseProposal", "closes_at", ahead(Duration.ofDays(2))),
                    row("step_key", "advisorSignature", "closes_at", ahead(Duration.ofDays(2))),
                    row("step_key", "nope", "closes_at", ahead(Duration.ofDays(2)))));
            fake.on("AS preview", List.of(row("id", "n1", "createdAt", ago(Duration.ofHours(1))), row("id", "n2", "createdAt", null)));

            var r = service.dashboard(user("f", "LECTURER"), true, null);

            assertEquals("FACULTY", r.get("role"));
            @SuppressWarnings("unchecked") var kpi = (Map<String, Object>) r.get("kpi");
            assertEquals(12L, ((Number) kpi.get("total")).longValue());
            assertEquals(1L, ((Number) kpi.get("completed")).longValue());
            assertTrue(((Number) kpi.get("overdue")).longValue() >= 4);
            assertEquals(2, ((List<?>) r.get("deadlines")).size());
            assertEquals(2, ((List<?>) r.get("notifications")).size());
            assertEquals(3, ((List<?>) r.get("lecturers")).size());
            assertEquals(6, ((List<?>) r.get("steps")).size());
            assertEquals(7, ((List<?>) r.get("stageDistribution")).size());
            var bottlenecks = (List<Map<String, Object>>) r.get("bottlenecks");
            var ids = bottlenecks.stream().map(b -> (String) b.get("id")).toList();
            assertTrue(ids.contains("waiting72"));
            assertTrue(ids.contains("nolecturer"));
            assertTrue(ids.contains("stage-advisorSignature"));
        }

        @Test
        @DisplayName("Given đợt không có nhóm Then KPI bằng 0 và không có nút thắt")
        void facultyEmpty() {
            var r = service.dashboard(user("f", "LECTURER"), true, null);
            assertEquals(List.of(), r.get("bottlenecks"));
            assertEquals(1, ((List<?>) r.get("stageDistribution")).size());
        }
    }

    @Nested
    @DisplayName("Giảng viên")
    class LecturerView {
        @Test
        @DisplayName("Given nhóm chờ GV và nhóm rủi ro When lecturer Then hàng đợi có link và mức độ đúng")
        @SuppressWarnings("unchecked")
        void lecturerQueue() {
            var rows = new ArrayList<Map<String, Object>>();
            rows.add(thesis("a", "x", "advisorSignature", "L", null, ago(Duration.ofDays(4)), null));
            rows.add(thesis("b", "x", "confirmGuidance", "L", ago(Duration.ofHours(1)), ago(Duration.ofHours(30)), null));
            rows.add(thesis("c", "x", "facultyApprove", "L", null, ago(Duration.ofHours(2)), null));
            rows.add(thesis("d", "x", "submitProposal", "L", ahead(Duration.ofHours(5)), null, null));
            rows.add(thesis("e", "x", "submitProposal", "L", ago(Duration.ofDays(2)), null, null));
            rows.add(thesis("f", "COMPLETED", null, "L", null, null, null));
            rows.add(thesis("g", "x", "submitFinal", "L", null, null, null));
            fake.on("tk.task_def_key_", rows);

            var r = service.dashboard(user("L", "LECTURER"), false, "r1");

            var queue = (List<Map<String, Object>>) r.get("attentionQueue");
            assertEquals(4, queue.size());
            assertEquals("CRITICAL", queue.get(0).get("severity"));
            var urls = queue.stream().map(q -> (String) q.get("primaryUrl")).toList();
            assertTrue(urls.contains("/lecturer/advising/proposals"));
            assertTrue(urls.contains("/lecturer/advising/guidance"));
            var kpi = (Map<String, Object>) r.get("kpi");
            assertEquals(7, ((Number) kpi.get("total")).intValue());
            assertEquals(1L, ((Number) kpi.get("completed")).longValue());
            assertEquals(2, ((List<?>) r.get("groups")).size() - 5);
            assertEquals("L", fake.last("tk.task_def_key_").params().get(1));
        }
    }

    @Nested
    @DisplayName("Sinh viên")
    class StudentView {
        @SuppressWarnings("unchecked")
        @Test
        @DisplayName("Given nhóm ở bước chỉnh sửa quá hạn When student Then có hành động, hạn, bài nộp")
        void studentRevision() {
            fake.on("tk.task_def_key_", List.of(thesis("g", "x", "reviseProposal", "L", ago(Duration.ofDays(1)), null, ago(Duration.ofDays(2)))));
            fake.on("round_step_windows", List.of(
                    row("step_key", "submitProposal", "closes_at", ahead(Duration.ofDays(1))),
                    row("step_key", "advisorSignature", "closes_at", ahead(Duration.ofDays(1))),
                    row("step_key", "nope", "closes_at", ahead(Duration.ofDays(1))),
                    row("step_key", "reviseProposal", "closes_at", ahead(Duration.ofDays(1))),
                    row("step_key", "submitFinal", "closes_at", ahead(Duration.ofDays(3))),
                    row("step_key", "submitFinal", "closes_at", ahead(Duration.ofDays(30))),
                    row("step_key", "submitFinal", "closes_at", ago(Duration.ofDays(1)))));
            fake.on("DESC LIMIT 1", List.of(row("step_key", "reviseProposal", "comment", "Sửa đi")));
            fake.on("count(*) FROM notifications", 3);
            fake.on("FROM thesis_submissions s WHERE", List.of(
                    row("id", "s1", "step_key", "submitProposal", "submitted_at", ago(Duration.ofDays(5)), "attachment_url", "u", "approved", true, "comment", "ok"),
                    row("id", "s2", "step_key", "zzz", "submitted_at", ago(Duration.ofDays(4)), "attachment_url", null, "approved", false, "comment", "no"),
                    row("id", "s3", "step_key", "advisorSignature", "submitted_at", ago(Duration.ofDays(3)), "attachment_url", null, "approved", null, "comment", null)));

            var r = service.dashboard(user("s", "STUDENT"), false, "r1");

            var stages = (List<Map<String, Object>>) r.get("stages");
            assertEquals("COMPLETED", stages.get(0).get("status"));
            assertEquals("COMPLETED", stages.get(1).get("status"));
            assertEquals("OVERDUE", stages.get(2).get("status"));
            assertEquals("LOCKED", stages.get(3).get("status"));
            var actions = (List<Map<String, Object>>) r.get("requiredActions");
            assertEquals("REVISE_SUBMISSION", actions.get(0).get("type"));
            assertEquals("Sửa đi", actions.get(0).get("description"));
            assertEquals("CRITICAL", actions.get(0).get("severity"));
            assertEquals(2, actions.size());
            assertEquals(3, ((List<?>) r.get("recentSubmissions")).size());
            var deadlines = (List<Map<String, Object>>) r.get("upcomingDeadlines");
            var statuses = deadlines.stream().map(d -> d.get("status")).toList();
            assertTrue(statuses.containsAll(List.of("OVERDUE", "DUE_SOON", "UPCOMING")));
        }

        @SuppressWarnings("unchecked")
        @Test
        @DisplayName("Given nhóm đang chờ giảng viên / khoa / bước đầu When student Then hành động chờ")
        void studentWaiting() {
            fake.on("tk.task_def_key_", List.of(thesis("g", "x", "advisorSignature", "L", null, ago(Duration.ofHours(1)), null)));
            var r = service.dashboard(user("s", "STUDENT"), false, "r1");
            var actions = (List<Map<String, Object>>) r.get("requiredActions");
            assertEquals("wait", actions.get(0).get("id"));
            assertEquals("SUBMITTED", ((List<Map<String, Object>>) r.get("stages")).get(1).get("status"));
        }

        @SuppressWarnings("unchecked")
        @Test
        @DisplayName("Given nhóm chờ Khoa When student Then nhãn Khoa")
        void studentWaitingFaculty() {
            fake.on("tk.task_def_key_", List.of(thesis("g", "x", "facultyApprove", "L", null, null, null)));
            var r = service.dashboard(user("s", "STUDENT"), false, "r1");
            var actions = (List<Map<String, Object>>) r.get("requiredActions");
            assertTrue(((String) actions.get(0).get("title")).contains("Khoa"));
        }

        @SuppressWarnings("unchecked")
        @Test
        @DisplayName("Given nhóm bước nộp đầu, có hạn, rủi ro cảnh báo Then hành động nộp WARNING")
        void studentSubmit() {
            fake.on("tk.task_def_key_", List.of(thesis("g", "x", "submitProposal", "L", ahead(Duration.ofHours(20)), null, null)));
            fake.on("round_step_windows", List.of(row("step_key", "submitProposal", "closes_at", ahead(Duration.ofHours(20)))));
            fake.on("count(*) FROM notifications", 0);
            var r = service.dashboard(user("s", "STUDENT"), false, "r1");
            var actions = (List<Map<String, Object>>) r.get("requiredActions");
            assertEquals(1, actions.size());
            assertEquals("SUBMIT_DOCUMENT", actions.get(0).get("type"));
            assertEquals("WARNING", actions.get(0).get("severity"));
            assertNull(actions.get(0).get("description"));
            assertEquals(1, ((List<?>) r.get("upcomingDeadlines")).size());
        }

        @SuppressWarnings("unchecked")
        @Test
        @DisplayName("Given nhóm không hạn, hoàn thành Then không có hành động và deadline")
        void studentCompleted() {
            fake.on("tk.task_def_key_", List.of(thesis("g", "COMPLETED", null, "L", null, null, null)));
            var r = service.dashboard(user("s", "STUDENT"), false, "r1");
            assertTrue(((List<?>) r.get("requiredActions")).isEmpty());
            assertTrue(((List<?>) r.get("upcomingDeadlines")).isEmpty());
            assertEquals("COMPLETED", ((List<Map<String, Object>>) r.get("stages")).get(5).get("status"));
        }

        @SuppressWarnings("unchecked")
        @Test
        @DisplayName("Given nhóm không xác định bước, không có hạn, không GV Then NORMAL stage rỗng vẫn dựng được")
        void studentUnknownStep() {
            fake.on("tk.task_def_key_", List.of(thesis("g", "unknown", null, null, null, null, null)));
            var r = service.dashboard(user("s", "STUDENT"), false, "r1");
            var project = (Map<String, Object>) r.get("project");
            assertEquals(0, project.get("progressPercent"));
            assertEquals("-", project.get("stageName"));
            assertTrue(((List<?>) r.get("requiredActions")).isEmpty());
        }
    }

    @Nested
    @DisplayName("Nhắc nhở")
    class Reminders {
        final User faculty = user("f", "LECTURER");
        final User lecturer = user("L", "LECTURER");
        final User student = user("s", "STUDENT");

        DashboardService.ReminderInput in(List<String> ids, String target, String subject, String body) {
            return new DashboardService.ReminderInput(ids, target, subject, body);
        }

        @Test
        @DisplayName("Preview: không có nhóm -> 0 người nhận, nội dung theo target")
        void previewEmpty() {
            var a = service.previewReminder(faculty, true, in(null, "STUDENT", null, null));
            assertEquals(0, a.get("recipientCount"));
            assertTrue(((String) a.get("subject")).contains("hoàn thành"));
            var b = service.previewReminder(faculty, true, in(List.of(), "LECTURER", null, null));
            assertTrue(((String) b.get("subject")).contains("xử lý"));
            assertTrue(((String) b.get("body")).contains("chờ bạn xử lý"));
        }

        @Test
        @DisplayName("Preview: faculty gửi cho giảng viên và sinh viên")
        void previewRecipients() {
            fake.on("FROM members m JOIN theses", List.of(row("thesis_id", "t", "user_id", "u", "full_name", "A")));
            fake.on("JOIN users u ON u.id=t.lecturer_id", List.of(row("thesis_id", "t", "user_id", "u", "full_name", "B"), row("thesis_id", "t2", "user_id", "u2", "full_name", "C")));
            var s = service.previewReminder(faculty, true, in(List.of("t"), "STUDENT", null, null));
            assertEquals(1, s.get("recipientCount"));
            var l = service.previewReminder(faculty, true, in(List.of("t", "t2"), "LECTURER", null, null));
            assertEquals(2, l.get("recipientCount"));
            assertEquals(List.of("B", "C"), l.get("sample"));
        }

        @Test
        @DisplayName("Preview: ràng buộc quyền và số lượng")
        void previewRules() {
            var many = new ArrayList<String>();
            for (int i = 0; i < 501; i++) many.add("g" + i);
            assertThrows(IllegalArgumentException.class, () -> service.previewReminder(faculty, true, in(many, "STUDENT", null, null)));
            assertThrows(AccessDeniedException.class, () -> service.previewReminder(student, false, in(List.of("a"), "STUDENT", null, null)));
            assertThrows(AccessDeniedException.class, () -> service.previewReminder(lecturer, false, in(List.of("a"), "LECTURER", null, null)));
            assertThrows(AccessDeniedException.class, () -> service.previewReminder(lecturer, false, in(List.of("a"), "STUDENT", null, null)));
            fake.on("FROM members m JOIN theses", List.of(row("thesis_id", "a", "user_id", "u", "full_name", "A")));
            assertEquals(1, service.previewReminder(lecturer, false, in(List.of("a"), "STUDENT", null, null)).get("recipientCount"));
            assertEquals("L", fake.last("t.lecturer_id=?").params().get(1));
        }

        @Test
        @DisplayName("Send: validate đầu vào")
        void sendValidation() {
            assertThrows(IllegalArgumentException.class, () -> service.sendReminder(faculty, true, in(List.of("a"), "STUDENT", null, "b")));
            assertThrows(IllegalArgumentException.class, () -> service.sendReminder(faculty, true, in(List.of("a"), "STUDENT", "s", " ")));
            assertThrows(IllegalArgumentException.class, () -> service.sendReminder(faculty, true, in(List.of("a"), "STUDENT", "s".repeat(256), "b")));
            assertThrows(IllegalArgumentException.class, () -> service.sendReminder(faculty, true, in(List.of("a"), "STUDENT", "s", "b".repeat(2001))));
            assertThrows(IllegalArgumentException.class, () -> service.sendReminder(faculty, true, in(List.of("a"), "STUDENT", "s", "b")));
            verify(audit, never()).record(any(), any(), any(), any(), any());
        }

        @Test
        @DisplayName("Send: gửi, bỏ qua bản ghi trùng, ghi audit cho nhóm có process instance")
        void sendOk() {
            fake.on("FROM members m JOIN theses", List.of(row("thesis_id", "a", "user_id", "u1", "full_name", "A"), row("thesis_id", "a", "user_id", "u2", "full_name", "B")));
            fake.on("INSERT INTO notifications", p -> "u1".equals(p.get(1)) ? 1 : 0);
            fake.on("SELECT process_instance_id FROM theses", p -> "a".equals(p.get(0)) ? List.of("pi-a") : List.of());
            var r = service.sendReminder(lecturer, false, in(List.of("a", "a", "b"), "STUDENT", " Nhắc ", " Nội dung "));
            assertEquals(1, r.get("sent"));
            assertEquals(1, r.get("skipped"));
            verify(audit, times(1)).record(eq("pi-a"), eq(lecturer), eq("DASHBOARD_REMINDER"), eq("dashboard"), any());
            assertEquals("/student/progress", fake.last("INSERT INTO notifications").params().get(4));
        }

        @Test
        @DisplayName("Send: faculty nhắc giảng viên dùng link advising")
        void sendLecturerTarget() {
            fake.on("JOIN users u ON u.id=t.lecturer_id", List.of(row("thesis_id", "a", "user_id", "u1", "full_name", "A")));
            var r = service.sendReminder(faculty, true, in(List.of("a"), "LECTURER", "s", "b"));
            assertEquals(1, r.get("sent"));
            assertEquals("/lecturer/advising/documents", fake.last("INSERT INTO notifications").params().get(4));
        }

        @Test
        @DisplayName("Send: giảng viên nhắc nhóm không thuộc phạm vi -> từ chối")
        void sendOutOfScope() {
            assertThrows(AccessDeniedException.class, () -> service.sendReminder(lecturer, false, in(List.of("a"), "STUDENT", "s", "b")));
        }
    }
}
