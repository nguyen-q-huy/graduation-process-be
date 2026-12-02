package com.example.graduationprocessbe.service;

import com.example.graduationprocessbe.service.DashboardService.Group;
import com.example.graduationprocessbe.service.DashboardService.Step;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.Date;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.stream.Collectors;

import static com.example.graduationprocessbe.service.DashboardService.indexOf;
import static com.example.graduationprocessbe.service.DashboardService.instant;
import static com.example.graduationprocessbe.service.DashboardService.m;

/**
 * Semester (thesis round) analytics for the faculty. Every metric carries its numerator and denominator, or null plus
 * a reason when the data cannot support it. Nothing here is estimated: missing history is reported, not filled in.
 */
@Service
@RequiredArgsConstructor
public class SemesterAnalyticsService {
    static final String VERSION = "1.0.0";
    private static final ZoneId ZONE = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final long LECTURER_SLA_HOURS = 72, FACULTY_SLA_HOURS = 48, IDLE_CRITICAL_DAYS = 14;
    private static final double NEAR_SLA_RATIO = 0.8;
    private static final int MIN_COMPLETENESS = 70, WARN_COMPLETENESS = 90;

    private final JdbcTemplate jdbc;
    private final DashboardService dashboard;

    public record Filters(String roundId, List<String> compare, String lecturerId, String stageKey, String riskLevel) {}

    // ------------------------------------------------------------------ helpers

    private static double round1(double v) { return Math.round(v * 10.0) / 10.0; }

    private static Double percentile(List<Double> values, double p) {
        if (values.isEmpty()) return null;
        var sorted = values.stream().sorted().toList();
        double rank = p * (sorted.size() - 1);
        int lo = (int) Math.floor(rank), hi = (int) Math.ceil(rank);
        return round1(sorted.get(lo) + (sorted.get(hi) - sorted.get(lo)) * (rank - lo));
    }

    private static Map<String, Object> quality(long valid, long excluded, Map<String, Long> reasons) {
        long total = valid + excluded;
        return m("validRecordCount", valid, "excludedRecordCount", excluded,
                "completenessPercent", total == 0 ? null : round1(valid * 100.0 / total),
                "exclusionReasons", reasons.entrySet().stream().filter(e -> e.getValue() > 0).map(e -> m("reason", e.getKey(), "count", e.getValue())).toList());
    }

    /** Ratio metric. thresholds = {target, critical} for higher-is-better; null for informational metrics. */
    private static Map<String, Object> ratio(String key, String name, long num, long den, double[] thresholds, Map<String, Object> dq, String emptyReason) {
        Object completeness = dq == null ? null : dq.get("completenessPercent");
        boolean lowQuality = completeness instanceof Double c && c < MIN_COMPLETENESS;
        Double value = den <= 0 || lowQuality ? null : round1(num * 100.0 / den);
        String reason = den <= 0 ? emptyReason : lowQuality ? "Dữ liệu đủ dưới " + MIN_COMPLETENESS + "%" : null;
        String status = value == null ? "NOT_AVAILABLE" : thresholds == null ? "INFO" : value >= thresholds[0] ? "GOOD" : value >= thresholds[1] ? "WARNING" : "CRITICAL";
        return m("key", key, "name", name, "unit", "PERCENT", "value", value, "numerator", value == null ? null : num, "denominator", value == null ? null : den,
                "target", thresholds == null ? null : thresholds[0], "criticalThreshold", thresholds == null ? null : thresholds[1],
                "status", status, "unavailableReason", reason, "dataQuality", dq);
    }

    private static Map<String, Object> unavailable(String key, String name, String reason) {
        return m("key", key, "name", name, "unit", "PERCENT", "value", null, "numerator", null, "denominator", null,
                "status", "NOT_AVAILABLE", "unavailableReason", reason, "dataQuality", null);
    }

    private static Map<String, Object> duration(String key, String name, String unit, List<Double> values, String emptyReason) {
        Double median = percentile(values, 0.5);
        return m("key", key, "name", name, "unit", unit, "value", median, "p90", percentile(values, 0.9), "sampleSize", values.size(),
                "status", median == null ? "NOT_AVAILABLE" : "INFO", "unavailableReason", median == null ? emptyReason : null);
    }

    private static String actorOf(Group g) { return g.waitingOn; }

    // ------------------------------------------------------------------ entry point

    public Map<String, Object> analytics(Filters f) {
        Instant now = Instant.now();
        var rounds = jdbc.queryForList("""
                SELECT r.id, r.code, r.name, r.active, s.starts_on, s.ends_on, (SELECT count(*) FROM theses t WHERE t.phase_id=r.id) AS group_count
                FROM thesis_rounds r LEFT JOIN semesters s ON s.id=r.semester_id ORDER BY r.active DESC, r.code DESC""");
        String chosen = rounds.stream().anyMatch(r -> r.get("id").equals(f.roundId())) ? f.roundId()
                : rounds.stream().max(Comparator.comparingLong(r -> ((Number) r.get("group_count")).longValue() + (Boolean.TRUE.equals(r.get("active")) ? 1_000_000L : 0))).map(r -> (String) r.get("id")).orElse(null);
        var roundOptions = rounds.stream().map(r -> m("id", r.get("id"), "code", r.get("code"), "name", r.get("name"), "active", r.get("active"), "groupCount", r.get("group_count"))).toList();
        var result = m("generatedAt", now.toString(), "timezone", ZONE.getId(), "calculationVersion", VERSION, "rounds", roundOptions, "roundId", chosen);
        if (chosen == null) return result;
        var round = rounds.stream().filter(r -> r.get("id").equals(chosen)).findFirst().orElseThrow();

        List<Group> all = dashboard.loadGroups(chosen, null, null);
        List<Group> groups = filter(all, f);
        List<Step> steps = all.isEmpty() ? List.of() : all.get(0).steps;
        var position = position(round, now);
        Set<String> ids = groups.stream().map(g -> g.id).collect(Collectors.toSet());

        var deadlines = deadlineStats(chosen, groups, steps, now);
        var feedback = feedbackStats(ids);
        var review = reviewStats(ids, steps);
        var backlog = backlog(groups, steps, now);

        var metrics = coreMetrics(groups, deadlines, feedback, review, round, now);
        result.put("round", m("id", chosen, "code", round.get("code"), "name", round.get("name"), "startsOn", String.valueOf(round.get("starts_on")), "endsOn", String.valueOf(round.get("ends_on"))));
        result.put("position", position);
        result.put("scope", m("groupCount", groups.size(), "totalGroupCount", all.size(), "filtered", groups.size() != all.size()));
        result.put("metrics", metrics);
        result.put("progress", progress(groups, steps, deadlines, position));
        result.put("deadlines", deadlines.view());
        result.put("operations", operations(backlog, review, groups, steps));
        result.put("quality", quality(feedback));
        result.put("outcomes", outcomes(groups, round, now));
        result.put("attention", attention(groups, steps, position, backlog, feedback, now));
        result.put("comparison", comparison(f, chosen, rounds, metrics, now));
        result.put("dataQuality", dataQuality(all, groups, deadlines, feedback, backlog));
        result.put("definitions", definitions());
        result.put("lecturers", all.stream().filter(g -> g.lecturerId != null).collect(Collectors.toMap(g -> g.lecturerId, g -> g.lecturerName, (a, b) -> a, LinkedHashMap::new))
                .entrySet().stream().sorted(Map.Entry.comparingByValue(Comparator.nullsLast(String::compareTo))).map(e -> m("id", e.getKey(), "name", e.getValue())).toList());
        result.put("steps", steps.stream().map(s -> m("key", s.key(), "name", s.label())).toList());
        return result;
    }

    private List<Group> filter(List<Group> all, Filters f) {
        return all.stream()
                .filter(g -> blank(f.lecturerId()) || ("none".equals(f.lecturerId()) ? g.lecturerId == null : f.lecturerId().equals(g.lecturerId)))
                .filter(g -> blank(f.stageKey()) || ("COMPLETED".equals(f.stageKey()) ? g.completed() : !g.completed() && g.current() != null && g.current().key().equals(f.stageKey())))
                .filter(g -> blank(f.riskLevel()) || f.riskLevel().equals(g.risk))
                .toList();
    }

    private static boolean blank(String s) { return s == null || s.isBlank(); }

    private Map<String, Object> position(Map<String, Object> round, Instant now) {
        if (!(round.get("starts_on") instanceof Date s) || !(round.get("ends_on") instanceof Date e))
            return m("available", false, "unavailableReason", "Đợt chưa gắn với học kỳ có ngày bắt đầu/kết thúc");
        LocalDate start = s.toLocalDate(), end = e.toLocalDate(), today = LocalDate.now(ZONE);
        long total = Math.max(1, ChronoUnit.DAYS.between(start, end) + 1);
        long elapsed = Math.min(total, Math.max(0, ChronoUnit.DAYS.between(start, today) + 1));
        return m("available", true, "elapsedDays", elapsed, "totalDays", total, "elapsedPercent", round1(elapsed * 100.0 / total),
                "academicWeek", today.isBefore(start) ? 0 : elapsed / 7 + 1, "status", today.isBefore(start) ? "PLANNED" : today.isAfter(end) ? "COMPLETED" : "ACTIVE");
    }

    // ------------------------------------------------------------------ deadlines

    private record Deadlines(List<Map<String, Object>> steps, long onTime, long late, long missing, long excluded, List<Double> lateDays, long windowsCount) {
        Map<String, Object> view() {
            long due = onTime + late + missing;
            return m("steps", steps, "onTime", onTime, "late", late, "missing", missing, "dueSubmissionCount", due,
                    "lateDays", duration("median_late_days", "Trung vị số ngày trễ", "DAYS", lateDays, "Chưa có bài nộp trễ"));
        }
    }

    private Deadlines deadlineStats(String roundId, List<Group> groups, List<Step> steps, Instant now) {
        var submissions = new HashMap<String, Instant>();
        Set<String> ids = groups.stream().map(g -> g.id).collect(Collectors.toSet());
        jdbc.queryForList("""
                SELECT s.thesis_id, s.step_key, min(s.submitted_at) AS first_at FROM thesis_submissions s
                JOIN theses t ON t.id=s.thesis_id WHERE t.phase_id=? AND s.submitted_at IS NOT NULL GROUP BY s.thesis_id, s.step_key""", roundId)
                .forEach(r -> { if (ids.contains(r.get("thesis_id"))) submissions.put(r.get("thesis_id") + "|" + r.get("step_key"), instant(r.get("first_at"))); });
        var rows = new ArrayList<Map<String, Object>>();
        long onTimeAll = 0, lateAll = 0, missingAll = 0, excludedAll = 0;
        var lateDays = new ArrayList<Double>();
        var windows = jdbc.queryForList("SELECT step_key, opens_at, closes_at FROM round_step_windows WHERE round_id=? AND closes_at IS NOT NULL", roundId);
        for (var w : windows) {
            int idx = indexOf(steps, (String) w.get("step_key"));
            if (idx < 0) continue;
            Step step = steps.get(idx);
            Instant closes = instant(w.get("closes_at"));
            boolean due = !closes.isAfter(now), submitStep = "STUDENT".equals(step.role());
            long onTime = 0, late = 0, missing = 0, excluded = 0, completed = 0, waitingNow = 0, atRisk = 0;
            for (Group g : groups) {
                boolean passed = g.completed() || g.index > idx;
                if (passed) completed++;
                if (!submitStep) continue;
                Instant at = submissions.get(g.id + "|" + step.key());
                if (at == null) {
                    if (passed) { excluded++; continue; }
                    if (due) missing++;
                    else { waitingNow++; if (!"NORMAL".equals(g.risk)) atRisk++; }
                } else if (!at.isAfter(closes)) onTime++;
                else { late++; lateDays.add(round1(Duration.between(closes, at).toMinutes() / 1440.0)); }
            }
            long required = groups.size() - excluded;
            if (due && submitStep) { onTimeAll += onTime; lateAll += late; missingAll += missing; excludedAll += excluded; }
            rows.add(m("stepKey", step.key(), "title", step.label(), "role", step.role(), "dueAt", closes.toString(), "state", due ? "DUE" : "NOT_DUE",
                    "isSubmission", submitStep, "required", submitStep ? required : groups.size(), "submitted", onTime + late, "onTime", onTime, "late", late, "missing", missing,
                    "notSubmitted", waitingNow, "atRisk", atRisk, "excluded", excluded, "completed", completed, "total", groups.size()));
        }
        rows.sort(Comparator.comparing(r -> (String) r.get("dueAt")));
        return new Deadlines(rows, onTimeAll, lateAll, missingAll, excludedAll, lateDays, windows.size());
    }

    // ------------------------------------------------------------------ review feedback and turnaround

    private record Feedback(long reviewed, long firstPass, long withRevision, long[] revisionBuckets, List<Double> revisions, long nullRows, Map<String, Integer> revisionsByThesis) {}

    private Feedback feedbackStats(Set<String> ids) {
        var byKey = new LinkedHashMap<String, List<Boolean>>();
        long nullRows = 0;
        for (var r : jdbc.queryForList("SELECT thesis_id, step_key, approved FROM thesis_feedback ORDER BY thesis_id, step_key, reviewed_at")) {
            String thesis = (String) r.get("thesis_id");
            if (!ids.contains(thesis)) continue;
            if (r.get("approved") == null) { nullRows++; continue; }
            byKey.computeIfAbsent(thesis + "|" + r.get("step_key"), k -> new ArrayList<>()).add((Boolean) r.get("approved"));
        }
        long firstPass = 0, withRevision = 0;
        var buckets = new long[4];
        var revisions = new ArrayList<Double>();
        var byThesis = new HashMap<String, Integer>();
        for (var e : byKey.entrySet()) {
            var flags = e.getValue();
            int rejected = 0;
            for (boolean ok : flags) { if (ok) break; rejected++; }
            if (flags.get(0)) firstPass++;
            if (rejected > 0) withRevision++;
            buckets[Math.min(rejected, 3)]++;
            revisions.add((double) rejected);
            byThesis.merge(e.getKey().substring(0, e.getKey().indexOf('|')), rejected, Integer::sum);
        }
        return new Feedback(byKey.size(), firstPass, withRevision, buckets, revisions, nullRows, byThesis);
    }

    private record Review(List<Double> lecturerHours, List<Double> facultyHours, long lecturerWithinSla, long facultyWithinSla) {}

    private Review reviewStats(Set<String> ids, List<Step> steps) {
        var roles = steps.stream().collect(Collectors.toMap(Step::key, Step::role, (a, b) -> a));
        var lecturer = new ArrayList<Double>();
        var faculty = new ArrayList<Double>();
        long lecturerOk = 0, facultyOk = 0;
        for (var r : jdbc.queryForList("""
                SELECT t.id AS thesis_id, h.task_def_key_ AS k, h.duration_ AS d FROM act_hi_taskinst h
                JOIN theses t ON t.process_instance_id=h.proc_inst_id_ WHERE h.end_time_ IS NOT NULL AND h.duration_ IS NOT NULL""")) {
            if (!ids.contains(r.get("thesis_id"))) continue;
            String role = roles.get((String) r.get("k"));
            double hours = ((Number) r.get("d")).doubleValue() / 3_600_000.0;
            if ("LECTURER".equals(role)) { lecturer.add(round1(hours)); if (hours <= LECTURER_SLA_HOURS) lecturerOk++; }
            else if (role != null && !"STUDENT".equals(role)) { faculty.add(round1(hours)); if (hours <= FACULTY_SLA_HOURS) facultyOk++; }
        }
        return new Review(lecturer, faculty, lecturerOk, facultyOk);
    }

    // ------------------------------------------------------------------ backlog

    private record Item(Group g, String waitingFor, Instant openedAt, long ageHours, String sla, long slaHours, String type) {}

    private List<Item> backlog(List<Group> groups, List<Step> steps, Instant now) {
        var items = new ArrayList<Item>();
        for (Group g : groups) {
            if (g.completed() || g.taskKey == null || g.waitingSince == null || actorOf(g) == null) continue;
            long age = Math.max(0, Duration.between(g.waitingSince, now).toHours());
            long sla = "LECTURER".equals(g.waitingOn) ? LECTURER_SLA_HOURS : "FACULTY".equals(g.waitingOn) ? FACULTY_SLA_HOURS : 0;
            String state = sla == 0 ? "NOT_APPLICABLE" : age >= sla ? "BREACHED" : age >= sla * NEAR_SLA_RATIO ? "NEAR_SLA" : "WITHIN_SLA";
            Step cur = g.current();
            String type = cur == null ? "OTHER" : "SUBMIT".equals(cur.kind()) ? "SUBMISSION_REQUIRED" : "REVIEW".equals(cur.kind()) ? "SUBMISSION_REVIEW" : "OTHER";
            items.add(new Item(g, g.waitingOn, g.waitingSince, age, state, sla, type));
        }
        return items;
    }

    private Map<String, Object> operations(List<Item> items, Review review, List<Group> groups, List<Step> steps) {
        long total = groups.size();
        var byActor = new LinkedHashMap<String, Long>();
        for (String a : List.of("STUDENT", "LECTURER", "FACULTY")) byActor.put(a, items.stream().filter(i -> i.waitingFor().equals(a)).count());
        var aging = new long[5];
        for (Item i : items) { long d = i.ageHours() / 24; aging[d < 1 ? 0 : d <= 3 ? 1 : d <= 7 ? 2 : d <= 14 ? 3 : 4]++; }
        var labels = List.of("Dưới 24 giờ", "1–3 ngày", "4–7 ngày", "8–14 ngày", "Trên 14 ngày");
        long breached = items.stream().filter(i -> "BREACHED".equals(i.sla())).count();
        long near = items.stream().filter(i -> "NEAR_SLA".equals(i.sla())).count();
        long slaResolved = review.lecturerHours().size() + review.facultyHours().size();
        long slaOk = review.lecturerWithinSla() + review.facultyWithinSla();

        var stageRows = new ArrayList<Map<String, Object>>();
        for (Step s : steps) {
            var atStage = items.stream().filter(i -> i.g().current() != null && i.g().current().key().equals(s.key())).toList();
            var stuck = atStage.stream().filter(i -> "BREACHED".equals(i.sla()) || !"NORMAL".equals(i.g().risk)).toList();
            if (stuck.isEmpty()) continue;
            stageRows.add(m("stepKey", s.key(), "name", s.label(), "affected", stuck.size(), "required", total, "ratePercent", round1(stuck.size() * 100.0 / total),
                    "waitingStudent", stuck.stream().filter(i -> i.waitingFor().equals("STUDENT")).count(),
                    "waitingLecturer", stuck.stream().filter(i -> i.waitingFor().equals("LECTURER")).count(),
                    "waitingFaculty", stuck.stream().filter(i -> i.waitingFor().equals("FACULTY")).count()));
        }
        stageRows.sort(Comparator.comparingLong((Map<String, Object> r) -> ((Number) r.get("affected")).longValue()).reversed());

        var table = items.stream().sorted(Comparator.comparing((Item i) -> !"BREACHED".equals(i.sla())).thenComparing(Comparator.comparingLong(Item::ageHours).reversed()))
                .limit(200).map(i -> m("groupId", i.g().id, "title", i.g().title, "lecturerName", i.g().lecturerName,
                        "stageName", i.g().current() == null ? "-" : i.g().current().label(), "type", i.type(), "waitingFor", i.waitingFor(),
                        "openedAt", i.openedAt().toString(), "ageHours", i.ageHours(), "slaState", i.sla(), "slaHours", i.slaHours(),
                        "dueAt", i.g().dueAt == null ? null : i.g().dueAt.toString(), "risk", i.g().risk)).toList();
        long inactive = groups.stream().filter(g -> !g.completed() && g.lastActivity != null && Duration.between(g.lastActivity, Instant.now()).toDays() >= IDLE_CRITICAL_DAYS).count();
        return m("openBacklog", items.size(), "affectedGroups", items.size(), "affectedGroupRate", total == 0 ? null : round1(items.size() * 100.0 / total),
                "byActor", byActor, "slaBreached", breached, "slaNear", near,
                "slaCompliance", ratio("sla_compliance_rate", "Xử lý trong SLA", slaOk, slaResolved, new double[]{90, 70}, null, "Chưa có tác vụ đã xử lý của giảng viên/Khoa"),
                "lecturerTurnaround", duration("lecturer_review_turnaround_hours", "Thời gian giảng viên xử lý", "HOURS", review.lecturerHours(), "Chưa có tác vụ giảng viên đã hoàn thành"),
                "facultyTurnaround", duration("faculty_approval_turnaround_hours", "Thời gian Khoa xử lý", "HOURS", review.facultyHours(), "Chưa có tác vụ Khoa đã hoàn thành"),
                "aging", java.util.stream.IntStream.range(0, 5).mapToObj(i -> m("label", labels.get(i), "count", aging[i])).toList(),
                "bottlenecks", stageRows, "inactiveGroups", inactive, "inactiveDays", IDLE_CRITICAL_DAYS, "items", table,
                "thresholds", m("lecturerSlaHours", LECTURER_SLA_HOURS, "facultySlaHours", FACULTY_SLA_HOURS, "nearSlaRatio", NEAR_SLA_RATIO));
    }

    // ------------------------------------------------------------------ summary metrics, progress, quality, outcomes

    private List<Map<String, Object>> coreMetrics(List<Group> groups, Deadlines d, Feedback fb, Review review, Map<String, Object> round, Instant now) {
        long total = groups.size();
        long completed = groups.stream().filter(Group::completed).count();
        long normal = groups.stream().filter(g -> !g.completed() && "NORMAL".equals(g.risk)).count();
        long warning = groups.stream().filter(g -> "WARNING".equals(g.risk)).count();
        long critical = groups.stream().filter(g -> "CRITICAL".equals(g.risk)).count();
        long noTask = groups.stream().filter(g -> !g.completed() && g.taskKey == null).count();
        var list = new ArrayList<Map<String, Object>>();
        list.add(m("key", "active_group_count", "name", "Tổng số nhóm", "unit", "COUNT", "value", total, "status", total == 0 ? "NOT_AVAILABLE" : "INFO",
                "unavailableReason", total == 0 ? "Đợt chưa có nhóm" : null));
        list.add(ratio("on_track_rate", "Nhóm đúng tiến độ", completed + normal, total, new double[]{85, 70},
                quality(total - noTask, noTask, Map.of("Nhóm chưa xác định được tác vụ hiện tại", noTask)), "Đợt chưa có nhóm"));
        list.add(ratio("warning_rate", "Nhóm có nguy cơ trễ", warning, total, null, null, "Đợt chưa có nhóm"));
        list.add(ratio("critical_rate", "Nhóm nghiêm trọng / trễ", critical, total, null, null, "Đợt chưa có nhóm"));
        long due = d.onTime() + d.late() + d.missing();
        list.add(ratio("on_time_submission_rate", "Nộp đúng hạn", d.onTime(), due, new double[]{90, 70},
                quality(due, d.excluded(), Map.of("Đã qua bước nhưng không có bản ghi nộp", d.excluded())), "Chưa có mốc nộp nào đến hạn"));
        list.add(ratio("completion_rate", "Hoàn thành đồ án", completed, total, null, null, "Đợt chưa có nhóm"));
        list.add(ratio("first_pass_approval_rate", "Duyệt ngay lần đầu", fb.firstPass(), fb.reviewed(), null,
                quality(fb.reviewed(), fb.nullRows(), Map.of("Phản hồi chưa có kết quả duyệt", fb.nullRows())), "Chưa có hồ sơ nào được duyệt"));
        long rev = review.lecturerHours().size() + review.facultyHours().size();
        list.add(ratio("sla_compliance_rate", "Xử lý trong SLA", review.lecturerWithinSla() + review.facultyWithinSla(), rev, new double[]{90, 70}, null, "Chưa có tác vụ đã xử lý"));
        list.add(duration("lecturer_review_turnaround_hours", "Thời gian giảng viên xử lý (trung vị)", "HOURS", review.lecturerHours(), "Chưa có tác vụ giảng viên đã hoàn thành"));
        return list;
    }

    private Map<String, Object> progress(List<Group> groups, List<Step> steps, Deadlines d, Map<String, Object> position) {
        var stages = new ArrayList<Map<String, Object>>();
        for (Step s : steps) {
            var at = groups.stream().filter(g -> !g.completed() && g.current() != null && g.current().key().equals(s.key())).toList();
            stages.add(m("key", s.key(), "name", s.label(), "normal", at.stream().filter(g -> "NORMAL".equals(g.risk)).count(),
                    "warning", at.stream().filter(g -> "WARNING".equals(g.risk)).count(), "critical", at.stream().filter(g -> "CRITICAL".equals(g.risk)).count()));
        }
        double actual = groups.isEmpty() ? 0 : groups.stream().mapToInt(g -> g.progress).average().orElse(0);
        Double expected = Boolean.TRUE.equals(position.get("available")) ? ((Number) position.get("elapsedPercent")).doubleValue() : null;
        var milestones = d.steps().stream().map(r -> m("stepKey", r.get("stepKey"), "title", r.get("title"), "dueAt", r.get("dueAt"), "state", r.get("state"),
                "completed", r.get("completed"), "required", r.get("total"))).toList();
        return m("stages", stages, "completed", groups.stream().filter(Group::completed).count(), "milestones", milestones,
                "actualPercent", groups.isEmpty() ? null : round1(actual), "expectedPercent", expected,
                "variance", groups.isEmpty() || expected == null ? null : round1(actual - expected),
                "expectedBasis", "Kế hoạch tuyến tính theo thời lượng học kỳ (hệ thống chưa lưu kế hoạch tiến độ từng tuần)",
                "weeklyHistory", m("available", false, "unavailableReason", "Chưa có snapshot hằng ngày nên chưa dựng được đường tiến độ theo tuần"),
                "stageDuration", m("available", false, "unavailableReason", "Chưa có mốc thời gian vào/ra từng giai đoạn đủ tin cậy"));
    }

    private Map<String, Object> quality(Feedback fb) {
        var labels = List.of("0 lần", "1 lần", "2 lần", "Từ 3 lần");
        return m("reviewedSubmissions", fb.reviewed(),
                "firstPass", ratio("first_pass_approval_rate", "Duyệt ngay lần đầu", fb.firstPass(), fb.reviewed(), null, null, "Chưa có hồ sơ nào được duyệt"),
                "revisionRate", ratio("revision_rate", "Có yêu cầu chỉnh sửa", fb.withRevision(), fb.reviewed(), null, null, "Chưa có hồ sơ nào được duyệt"),
                "medianRevisions", percentile(fb.revisions(), 0.5),
                "revisionDistribution", java.util.stream.IntStream.range(0, 4).mapToObj(i -> m("label", labels.get(i), "count", fb.revisionBuckets()[i])).toList(),
                "rubric", m("available", false, "unavailableReason", "Hệ thống chưa lưu rubric chấm điểm"),
                "grades", m("available", false, "unavailableReason", "Hệ thống chưa lưu điểm đồ án"));
    }

    private Map<String, Object> outcomes(List<Group> groups, Map<String, Object> round, Instant now) {
        long completed = groups.stream().filter(Group::completed).count();
        boolean ended = round.get("ends_on") instanceof Date e && LocalDate.now(ZONE).isAfter(e.toLocalDate());
        return m("provisional", !ended, "note", ended ? null : "Học kỳ chưa kết thúc: đây là kết quả tạm thời",
                "completion", ratio("completion_rate", "Hoàn thành đồ án", completed, groups.size(), null, null, "Đợt chưa có nhóm"),
                "defenseEligibility", m("available", false, "unavailableReason", "Hệ thống chưa ghi nhận điều kiện bảo vệ"),
                "passRate", m("available", false, "unavailableReason", "Hệ thống chưa ghi nhận kết quả đạt/không đạt"),
                "withdrawn", m("available", false, "unavailableReason", "Hệ thống chưa ghi nhận nhóm rút/hủy/tạm dừng"));
    }

    // ------------------------------------------------------------------ attention list

    private List<Map<String, Object>> attention(List<Group> groups, List<Step> steps, Map<String, Object> position, List<Item> items, Feedback fb, Instant now) {
        var itemByGroup = items.stream().collect(Collectors.toMap(i -> i.g().id, i -> i, (a, b) -> a));
        Double expected = Boolean.TRUE.equals(position.get("available")) ? ((Number) position.get("elapsedPercent")).doubleValue() : null;
        var rows = new ArrayList<Map<String, Object>>();
        for (Group g : groups) {
            if (g.completed()) continue;
            Item item = itemByGroup.get(g.id);
            boolean breached = item != null && "BREACHED".equals(item.sla());
            if ("NORMAL".equals(g.risk) && !breached) continue;
            long overdueDays = g.dueAt != null && g.dueAt.isBefore(now) ? Math.max(1, Duration.between(g.dueAt, now).toDays()) : 0;
            double gap = expected == null ? 0 : Math.max(0, expected - g.progress);
            long idle = g.lastActivity == null ? 0 : Duration.between(g.lastActivity, now).toDays();
            long age = item == null ? 0 : item.ageHours();
            double score = Math.min(overdueDays / 14.0, 1) * 35 + Math.min(gap / 10.0, 1) * 25 + Math.min(idle / 14.0, 1) * 20
                    + (item == null || item.slaHours() == 0 ? 0 : Math.min(age / (item.slaHours() * 2.0), 1)) * 15
                    + Math.min(fb.revisionsByThesis().getOrDefault(g.id, 0) / 3.0, 1) * 5;
            String reason = g.reason != null ? g.reason : breached ? "Chờ " + ("LECTURER".equals(g.waitingOn) ? "giảng viên" : "Khoa") + " xử lý vượt SLA " + item.slaHours() + " giờ" : "Cần chú ý";
            rows.add(m("id", g.id, "title", g.title, "members", g.members, "lecturerId", g.lecturerId, "lecturerName", g.lecturerName,
                    "stageKey", g.currentKey, "stageName", g.current() == null ? "-" : g.current().label(), "progressPercent", g.progress,
                    "progressGap", expected == null ? null : round1(g.progress - expected), "dueAt", g.dueAt == null ? null : g.dueAt.toString(),
                    "reason", reason, "waitingOn", g.waitingOn, "issueAgeDays", Math.max(overdueDays, age / 24),
                    "risk", breached && "NORMAL".equals(g.risk) ? "WARNING" : g.risk, "priorityScore", round1(score)));
        }
        rows.sort(Comparator.comparingDouble((Map<String, Object> r) -> ((Number) r.get("priorityScore")).doubleValue()).reversed());
        return rows.stream().limit(300).toList();
    }

    // ------------------------------------------------------------------ comparison and data quality

    private Map<String, Object> comparison(Filters f, String chosen, List<Map<String, Object>> rounds, List<Map<String, Object>> current, Instant now) {
        var others = new ArrayList<Map<String, Object>>();
        var ids = f.compare() == null ? List.<String>of() : f.compare().stream().filter(id -> !id.equals(chosen)).distinct().limit(3).toList();
        for (String id : ids) {
            var round = rounds.stream().filter(r -> r.get("id").equals(id)).findFirst().orElse(null);
            if (round == null) continue;
            var groups = filter(dashboard.loadGroups(id, null, null), new Filters(id, List.of(), f.lecturerId(), null, null));
            var set = groups.stream().map(g -> g.id).collect(Collectors.toSet());
            List<Step> steps = groups.isEmpty() ? List.of() : groups.get(0).steps;
            var metrics = coreMetrics(groups, deadlineStats(id, groups, steps, now), feedbackStats(set), reviewStats(set, steps), round, now);
            others.add(m("roundId", id, "code", round.get("code"), "name", round.get("name"), "groupCount", groups.size(), "metrics", metrics));
        }
        return m("basis", "CURRENT_STATE", "note", "So sánh theo trạng thái hiện tại của từng đợt. Chưa có snapshot hằng ngày nên chưa so được cùng thời điểm tương đối của kỳ trước.",
                "snapshotAvailable", false, "rounds", others);
    }

    private Map<String, Object> dataQuality(List<Group> all, List<Group> groups, Deadlines d, Feedback fb, List<Item> items) {
        long noLecturer = groups.stream().filter(g -> g.lecturerId == null).count();
        long noTask = groups.stream().filter(g -> !g.completed() && (g.taskKey == null || g.waitingSince == null)).count();
        long noActivity = groups.stream().filter(g -> !g.completed() && g.lastActivity == null).count();
        long noSteps = groups.stream().filter(g -> g.steps.isEmpty()).count();
        var issues = new ArrayList<Map<String, Object>>();
        long total = groups.size();
        BiConsumerIssue add = (key, label, count) -> { if (count > 0) issues.add(m("key", key, "label", label, "count", count, "total", total)); };
        add.accept("no_lecturer", "Nhóm chưa có giảng viên hướng dẫn", noLecturer);
        add.accept("no_open_task", "Nhóm chưa xác định được tác vụ đang chờ (thiếu waitingFor/openedAt), không tính vào thời gian chờ", noTask);
        add.accept("no_activity", "Nhóm chưa có hoạt động nộp/duyệt nào được ghi nhận", noActivity);
        add.accept("no_steps", "Nhóm chưa có quy trình", noSteps);
        add.accept("submission_without_record", "Nhóm đã qua bước nhưng không có bản ghi nộp (loại khỏi tỷ lệ nộp đúng hạn)", d.excluded());
        add.accept("feedback_without_result", "Phản hồi chưa có kết quả duyệt", fb.nullRows());
        var completeness = List.of(
                m("metricKey", "on_time_submission_rate", "validRecordCount", d.onTime() + d.late() + d.missing(), "excludedRecordCount", d.excluded()),
                m("metricKey", "waiting_time", "validRecordCount", items.size(), "excludedRecordCount", noTask));
        return m("issues", issues, "completeness", completeness, "warnThreshold", WARN_COMPLETENESS, "minThreshold", MIN_COMPLETENESS,
                "source", "Cơ sở dữ liệu hệ thống (nhóm, bản nộp, phản hồi, tác vụ Flowable, cửa sổ nộp theo đợt)",
                "scopeGroupCount", groups.size(), "totalGroupCount", all.size());
    }

    private interface BiConsumerIssue { void accept(String key, String label, long count); }

    private List<Map<String, Object>> definitions() {
        return List.of(
                m("key", "on_track_rate", "displayName", "Nhóm đúng tiến độ", "formula", "(nhóm hoàn thành + nhóm có mức độ Bình thường) / tổng số nhóm × 100",
                        "exclusions", List.of("Dữ liệu chưa xác định được tác vụ hiện tại tính vào chất lượng dữ liệu"), "target", 85, "criticalThreshold", 70, "owner", "Khoa", "calculationVersion", VERSION),
                m("key", "on_time_submission_rate", "displayName", "Nộp đúng hạn", "formula", "bản nộp không muộn hơn hạn / bản nộp bắt buộc đã đến hạn × 100",
                        "exclusions", List.of("Mốc chưa đến hạn", "Nhóm đã qua bước nhưng không có bản ghi nộp"), "target", 90, "criticalThreshold", 70, "owner", "Khoa", "calculationVersion", VERSION),
                m("key", "sla_compliance_rate", "displayName", "Xử lý trong SLA", "formula", "tác vụ giảng viên/Khoa hoàn thành trong SLA / tác vụ đã hoàn thành × 100",
                        "exclusions", List.of("Tác vụ của sinh viên (đã có hạn nộp)"), "target", 90, "criticalThreshold", 70, "owner", "Khoa", "calculationVersion", VERSION,
                        "note", "SLA giảng viên " + LECTURER_SLA_HOURS + " giờ, Khoa " + FACULTY_SLA_HOURS + " giờ (giờ lịch)"),
                m("key", "first_pass_approval_rate", "displayName", "Duyệt ngay lần đầu", "formula", "(nhóm, bước) có phản hồi đầu tiên là Đạt / (nhóm, bước) đã được phản hồi × 100",
                        "exclusions", List.of("Hồ sơ chưa được duyệt", "Phản hồi chưa có kết quả"), "owner", "Khoa", "calculationVersion", VERSION,
                        "note", "Tỷ lệ cao không tự động chứng minh chất lượng cao"),
                m("key", "completion_rate", "displayName", "Hoàn thành đồ án", "formula", "nhóm hoàn thành / tổng số nhóm × 100", "exclusions", List.of(), "owner", "Khoa", "calculationVersion", VERSION));
    }
}
