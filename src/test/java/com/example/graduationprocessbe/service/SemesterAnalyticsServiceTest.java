package com.example.graduationprocessbe.service;

import com.example.graduationprocessbe.service.DashboardService.Group;
import com.example.graduationprocessbe.service.DashboardService.Step;
import com.example.graduationprocessbe.service.SemesterAnalyticsService.Filters;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.sql.Date;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static com.example.graduationprocessbe.service.FakeJdbc.row;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@DisplayName("SemesterAnalyticsService")
@SuppressWarnings("unchecked")
class SemesterAnalyticsServiceTest {
    static final List<Step> STEPS = List.of(
            new Step("submitProposal", "Nộp đề cương", "SUBMIT", "STUDENT"),
            new Step("advisorSignature", "GV ký", "REVIEW", "LECTURER"),
            new Step("reviseProposal", "Sửa đề cương", "SUBMIT", "STUDENT"),
            new Step("facultyApprove", "Khoa duyệt", "REVIEW", "FACULTY"),
            new Step("confirmGuidance", "GV xác nhận", "REVIEW", "LECTURER"),
            new Step("notice", "Thông báo", "INFO", "FACULTY"));

    FakeJdbc fake;
    DashboardService dashboard;
    SemesterAnalyticsService service;

    static Timestamp ago(Duration d) { return Timestamp.from(Instant.now().minus(d)); }
    static Instant agoI(Duration d) { return Instant.now().minus(d); }

    static Group grp(String id, String lecturer, int index, String taskKey, String waitingOn, String risk, Instant since, Instant activity) {
        Group g = new Group();
        g.id = id; g.title = "T-" + id; g.lecturerId = lecturer; g.lecturerName = lecturer == null ? null : "Name-" + lecturer;
        g.steps = STEPS; g.index = index; g.taskKey = taskKey; g.currentKey = index >= STEPS.size() ? "COMPLETED" : "cur";
        g.waitingOn = waitingOn; g.risk = risk; g.waitingSince = since; g.lastActivity = activity;
        g.progress = index < 0 ? 0 : Math.min(100, index * 100 / STEPS.size());
        g.members = new ArrayList<>(List.of(Map.of("id", "m")));
        return g;
    }

    static Map<String, Object> round(String id, String code, boolean active, LocalDate start, LocalDate end, long groups) {
        return row("id", id, "code", code, "name", "Đợt " + code, "active", active,
                "starts_on", start == null ? null : Date.valueOf(start), "ends_on", end == null ? null : Date.valueOf(end), "group_count", groups);
    }

    static Filters f(String roundId) { return new Filters(roundId, null, null, null, null); }

    List<Group> richGroups() {
        var list = new ArrayList<Group>();
        list.add(grp("g1", "L1", 6, null, null, "NORMAL", null, agoI(Duration.ofDays(1))));
        list.add(grp("g2", "L1", 0, "submitProposal", "STUDENT", "NORMAL", agoI(Duration.ofDays(2)), agoI(Duration.ofDays(1))));
        var g3 = grp("g3", "L2", 1, "advisorSignature", "LECTURER", "WARNING", agoI(Duration.ofHours(100)), agoI(Duration.ofDays(20)));
        g3.dueAt = agoI(Duration.ofDays(20));
        list.add(g3);
        list.add(grp("g4", "L2", 3, "facultyApprove", "FACULTY", "NORMAL", agoI(Duration.ofHours(40)), agoI(Duration.ofDays(1))));
        var g5 = grp("g5", "L3", 4, "confirmGuidance", "LECTURER", "CRITICAL", agoI(Duration.ofHours(1)), agoI(Duration.ofHours(1)));
        g5.reason = "Lý do riêng"; g5.dueAt = agoI(Duration.ofHours(30));
        list.add(g5);
        list.add(grp("g6", null, 0, null, "STUDENT", "NORMAL", null, null));
        var g7 = grp("g7", "L3", 5, "notice", "X", "WARNING", agoI(Duration.ofDays(10)), agoI(Duration.ofDays(1)));
        g7.dueAt = Instant.now().plus(Duration.ofDays(2));
        list.add(g7);
        list.add(grp("g8", "L3", -1, "t", "STUDENT", "NORMAL", agoI(Duration.ofDays(10)), agoI(Duration.ofDays(1))));
        list.add(grp("g9", "L1", 2, "reviseProposal", "STUDENT", "WARNING", agoI(Duration.ofDays(20)), agoI(Duration.ofDays(1))));
        var g10 = grp("g10", "L1", 2, "t", "STUDENT", "NORMAL", null, agoI(Duration.ofDays(1)));
        g10.steps = List.of();
        list.add(g10);
        list.add(grp("g11", "L2", 3, "facultyApprove", "FACULTY", "NORMAL", agoI(Duration.ofHours(60)), null));
        return list;
    }

    @BeforeEach
    void setUp() {
        fake = new FakeJdbc();
        dashboard = mock(DashboardService.class);
        service = new SemesterAnalyticsService(fake.jdbc, dashboard);
    }

    void rounds(Map<String, Object>... rows) {
        fake.on("LEFT JOIN semesters", List.of(rows));
    }

    Map<String, Object> metric(Map<String, Object> r, String key) {
        return ((List<Map<String, Object>>) r.get("metrics")).stream().filter(m -> key.equals(m.get("key"))).findFirst().orElseThrow();
    }

    @Nested
    @DisplayName("Chọn đợt")
    class RoundSelection {
        @Test
        @DisplayName("Given không có đợt Then chỉ trả về danh sách rỗng và roundId null")
        void noRounds() {
            var r = service.analytics(f(null));
            assertNull(r.get("roundId"));
            assertTrue(((List<?>) r.get("rounds")).isEmpty());
            assertFalse(r.containsKey("metrics"));
        }

        @Test
        @DisplayName("Given roundId không khớp Then chọn đợt đang active / nhiều nhóm nhất; roundId khớp thì giữ")
        void autoChoose() {
            var today = LocalDate.now();
            rounds(round("a", "A", false, today.minusDays(10), today.plusDays(10), 50),
                    round("b", "B", true, today.minusDays(10), today.plusDays(10), 1));
            assertEquals("b", service.analytics(f("zzz")).get("roundId"));
            assertEquals("a", service.analytics(f("a")).get("roundId"));
        }

        @Test
        @DisplayName("Given đợt không gắn học kỳ Then position không khả dụng, kết quả tạm thời")
        void noSemester() {
            rounds(round("a", "A", true, null, null, 0));
            var r = service.analytics(f("a"));
            var pos = (Map<String, Object>) r.get("position");
            assertEquals(false, pos.get("available"));
            assertEquals(true, ((Map<String, Object>) r.get("outcomes")).get("provisional"));
            assertEquals("NOT_AVAILABLE", metric(r, "active_group_count").get("status"));
        }

        @Test
        @DisplayName("Given học kỳ chưa bắt đầu / đã kết thúc Then PLANNED / COMPLETED")
        void positions() {
            var today = LocalDate.now();
            rounds(round("p", "P", true, today.plusDays(5), today.plusDays(20), 0));
            var planned = (Map<String, Object>) service.analytics(f("p")).get("position");
            assertEquals("PLANNED", planned.get("status"));
            assertEquals(0L, planned.get("academicWeek"));

            setUp();
            rounds(round("e", "E", true, today.minusDays(40), today.minusDays(10), 0));
            var r = service.analytics(f("e"));
            assertEquals("COMPLETED", ((Map<String, Object>) r.get("position")).get("status"));
            assertEquals(false, ((Map<String, Object>) r.get("outcomes")).get("provisional"));
        }
    }

    @Nested
    @DisplayName("Phân tích đầy đủ")
    class FullAnalytics {
        void data(LocalDate start, LocalDate end) {
            rounds(round("r1", "R1", true, start, end, 11), round("r2", "R2", false, start, end, 2));
            when(dashboard.loadGroups("r1", null, null)).thenReturn(richGroups());
            var other = richGroups().subList(0, 3);
            when(dashboard.loadGroups("r2", null, null)).thenReturn(other);
            fake.on("min(s.submitted_at)", List.of(
                    row("thesis_id", "g2", "step_key", "submitProposal", "first_at", ago(Duration.ofDays(5))),
                    row("thesis_id", "g3", "step_key", "submitProposal", "first_at", ago(Duration.ofDays(1))),
                    row("thesis_id", "g9", "step_key", "submitProposal", "first_at", ago(Duration.ofDays(1))),
                    row("thesis_id", "zzz", "step_key", "submitProposal", "first_at", ago(Duration.ofDays(1)))));
            fake.on("round_step_windows", List.of(
                    row("step_key", "submitProposal", "closes_at", ago(Duration.ofDays(3))),
                    row("step_key", "reviseProposal", "closes_at", Timestamp.from(Instant.now().plus(Duration.ofDays(3)))),
                    row("step_key", "advisorSignature", "closes_at", ago(Duration.ofDays(1))),
                    row("step_key", "nope", "closes_at", ago(Duration.ofDays(1)))));
            fake.on("approved FROM thesis_feedback", List.of(
                    row("thesis_id", "g2", "step_key", "submitProposal", "approved", true),
                    row("thesis_id", "g3", "step_key", "submitProposal", "approved", false),
                    row("thesis_id", "g3", "step_key", "submitProposal", "approved", false),
                    row("thesis_id", "g3", "step_key", "submitProposal", "approved", false),
                    row("thesis_id", "g3", "step_key", "submitProposal", "approved", true),
                    row("thesis_id", "g3", "step_key", "advisorSignature", "approved", false),
                    row("thesis_id", "g3", "step_key", "advisorSignature", "approved", true),
                    row("thesis_id", "g4", "step_key", "submitProposal", "approved", null),
                    row("thesis_id", "g5", "step_key", "submitProposal", "approved", false),
                    row("thesis_id", "zzz", "step_key", "submitProposal", "approved", true)));
            fake.on("act_hi_taskinst", List.of(
                    row("thesis_id", "g2", "k", "advisorSignature", "d", 3_600_000L),
                    row("thesis_id", "g2", "k", "advisorSignature", "d", 100 * 3_600_000L),
                    row("thesis_id", "g2", "k", "facultyApprove", "d", 5 * 3_600_000L),
                    row("thesis_id", "g2", "k", "facultyApprove", "d", 60 * 3_600_000L),
                    row("thesis_id", "g2", "k", "submitProposal", "d", 3_600_000L),
                    row("thesis_id", "g2", "k", "unknownKey", "d", 3_600_000L),
                    row("thesis_id", "zzz", "k", "advisorSignature", "d", 3_600_000L)));
        }

        @Test
        @DisplayName("Given dữ liệu phong phú When analytics Then đầy đủ các khối và số liệu đúng")
        void rich() {
            var today = LocalDate.now();
            data(today.minusDays(30), today.plusDays(60));

            var r = service.analytics(new Filters("r1", List.of("r1", "r2", "r2", "bad", "x", "y", "z"), null, null, null));

            assertEquals("r1", r.get("roundId"));
            var scope = (Map<String, Object>) r.get("scope");
            assertEquals(11, scope.get("groupCount"));
            assertEquals(false, scope.get("filtered"));
            assertEquals("ACTIVE", ((Map<String, Object>) r.get("position")).get("status"));
            assertEquals(11L, metric(r, "active_group_count").get("value"));
            assertEquals("INFO", metric(r, "warning_rate").get("status"));
            assertNull(metric(r, "on_time_submission_rate").get("value"));
            assertEquals("NOT_AVAILABLE", metric(r, "on_time_submission_rate").get("status"));
            assertEquals(2, ((Map<String, Object>) ((Map<String, Object>) r.get("deadlines")).get("lateDays")).get("sampleSize"));

            var ops = (Map<String, Object>) r.get("operations");
            assertEquals(8, ops.get("openBacklog"));
            assertTrue(((Number) ops.get("slaBreached")).longValue() >= 2);
            assertTrue(((Number) ops.get("slaNear")).longValue() >= 1);
            assertEquals(5, ((List<?>) ops.get("aging")).size());
            assertFalse(((List<?>) ops.get("bottlenecks")).isEmpty());
            var items = (List<Map<String, Object>>) ops.get("items");
            assertEquals("BREACHED", items.get(0).get("slaState"));
            assertTrue(items.stream().anyMatch(i -> "NOT_APPLICABLE".equals(i.get("slaState"))));
            assertTrue(items.stream().anyMatch(i -> "SUBMISSION_REQUIRED".equals(i.get("type"))));
            assertTrue(items.stream().anyMatch(i -> "SUBMISSION_REVIEW".equals(i.get("type"))));
            assertTrue(items.stream().anyMatch(i -> "OTHER".equals(i.get("type")) && "-".equals(i.get("stageName"))));
            assertEquals(4L, ((Map<String, Object>) ops.get("slaCompliance")).get("denominator"));
            assertEquals(50.0, ((Map<String, Object>) ops.get("slaCompliance")).get("value"));

            var quality = (Map<String, Object>) r.get("quality");
            assertEquals(4L, quality.get("reviewedSubmissions"));
            var distribution = (List<Map<String, Object>>) quality.get("revisionDistribution");
            assertEquals(4, distribution.size());

            var attention = (List<Map<String, Object>>) r.get("attention");
            assertFalse(attention.isEmpty());
            assertTrue(attention.stream().anyMatch(a -> "Lý do riêng".equals(a.get("reason"))));
            assertTrue(attention.stream().anyMatch(a -> ((String) a.get("reason")).startsWith("Chờ Khoa")));
            assertTrue(attention.stream().anyMatch(a -> ((String) a.get("reason")).startsWith("Chờ giảng viên")));
            for (int i = 1; i < attention.size(); i++)
                assertTrue(((Number) attention.get(i - 1).get("priorityScore")).doubleValue() >= ((Number) attention.get(i).get("priorityScore")).doubleValue());

            var comparison = (Map<String, Object>) r.get("comparison");
            assertEquals(1, ((List<?>) comparison.get("rounds")).size());
            var dq = (Map<String, Object>) r.get("dataQuality");
            var issueKeys = ((List<Map<String, Object>>) dq.get("issues")).stream().map(x -> x.get("key")).toList();
            assertTrue(issueKeys.containsAll(List.of("no_lecturer", "no_open_task", "no_activity", "no_steps", "submission_without_record", "feedback_without_result")));
            assertEquals(5, ((List<?>) r.get("definitions")).size());
            assertEquals(3, ((List<?>) r.get("lecturers")).size());
            assertEquals(6, ((List<?>) r.get("steps")).size());
            assertEquals(6, ((List<?>) ((Map<String, Object>) r.get("progress")).get("stages")).size());
        }

        @Test
        @DisplayName("Given học kỳ không có ngày Then so sánh tiến độ kỳ vọng null")
        void noDatesAttention() {
            data(null, null);
            var r = service.analytics(f("r1"));
            var progress = (Map<String, Object>) r.get("progress");
            assertNull(progress.get("expectedPercent"));
            assertNull(progress.get("variance"));
            var attention = (List<Map<String, Object>>) r.get("attention");
            assertTrue(attention.stream().allMatch(a -> a.get("progressGap") == null));
        }

        @Test
        @DisplayName("Given bộ lọc Then scope thu hẹp đúng")
        void filters() {
            var today = LocalDate.now();
            data(today.minusDays(30), today.plusDays(60));
            var none = service.analytics(new Filters("r1", null, "none", null, null));
            assertEquals(1, ((Map<String, Object>) none.get("scope")).get("groupCount"));
            assertEquals(true, ((Map<String, Object>) none.get("scope")).get("filtered"));
            var lec = service.analytics(new Filters("r1", null, "L2", null, null));
            assertEquals(3, ((Map<String, Object>) lec.get("scope")).get("groupCount"));
            var done = service.analytics(new Filters("r1", null, null, "COMPLETED", null));
            assertEquals(1, ((Map<String, Object>) done.get("scope")).get("groupCount"));
            var stage = service.analytics(new Filters("r1", null, " ", "facultyApprove", ""));
            assertEquals(2, ((Map<String, Object>) stage.get("scope")).get("groupCount"));
            var risk = service.analytics(new Filters("r1", null, null, null, "CRITICAL"));
            assertEquals(1, ((Map<String, Object>) risk.get("scope")).get("groupCount"));
        }
    }

    @Nested
    @DisplayName("Ngưỡng trạng thái tỷ lệ")
    class RatioStatus {
        String onTrackStatus(int completed, int critical, int noTask) {
            var today = LocalDate.now();
            rounds(round("r1", "R1", true, today.minusDays(5), today.plusDays(5), 4));
            var list = new ArrayList<Group>();
            for (int i = 0; i < completed; i++) list.add(grp("c" + i, "L", 6, null, null, "NORMAL", null, null));
            for (int i = 0; i < critical; i++) list.add(grp("k" + i, "L", 0, "submitProposal", "STUDENT", "CRITICAL", null, null));
            for (int i = 0; i < noTask; i++) list.add(grp("n" + i, "L", 0, null, "STUDENT", "NORMAL", null, null));
            when(dashboard.loadGroups(eq("r1"), any(), any())).thenReturn(list);
            return (String) metric(service.analytics(f("r1")), "on_track_rate").get("status");
        }

        @Test
        @DisplayName("GOOD / WARNING / CRITICAL theo ngưỡng 85 và 70")
        void thresholds() {
            assertEquals("GOOD", onTrackStatus(4, 0, 0));
            setUp();
            assertEquals("WARNING", onTrackStatus(3, 1, 0));
            setUp();
            assertEquals("CRITICAL", onTrackStatus(1, 3, 0));
        }

        @Test
        @DisplayName("Dữ liệu đủ dưới 70% -> NOT_AVAILABLE kèm lý do")
        void lowQuality() {
            assertEquals("NOT_AVAILABLE", onTrackStatus(1, 0, 3));
            var r = service.analytics(f("r1"));
            assertEquals("Dữ liệu đủ dưới 70%", metric(r, "on_track_rate").get("unavailableReason"));
        }
    }
}
