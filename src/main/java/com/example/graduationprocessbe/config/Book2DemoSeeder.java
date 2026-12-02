package com.example.graduationprocessbe.config;

import com.example.graduationprocessbe.entity.Role;
import com.example.graduationprocessbe.entity.Thesis;
import com.example.graduationprocessbe.entity.User;
import com.example.graduationprocessbe.entity.UserRole;
import com.example.graduationprocessbe.repository.RoleRepository;
import com.example.graduationprocessbe.repository.ThesisRepository;
import com.example.graduationprocessbe.repository.UserRepository;
import com.example.graduationprocessbe.repository.UserRoleRepository;
import com.example.graduationprocessbe.service.AuditLogService;
import com.example.graduationprocessbe.service.CoreWorkflowService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.flowable.engine.RuntimeService;
import org.flowable.engine.TaskService;
import org.flowable.task.api.Task;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Demo data from the faculty's Book2 spreadsheet: lecturer and student (MSSV) accounts, registered theses spread
 * across the workflow stages, unassigned topics, and the round schedule extended to the end of February 2027.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class Book2DemoSeeder {
    private static final String ROUND_CODE = "HK12026";
    private static final String[][] DATASETS = {{"book2-demo-v1", "book2-demo.json"}, {"book2-sheet2-v1", "sheet2-demo.json"}};
    private static final String EXTEND_MARKER = "round-hk12026-extend-2027-02-v1";
    private static final ZoneId ZONE = ZoneId.of("Asia/Ho_Chi_Minh");
    // Stages (workflow step the thesis is currently waiting at); COMPLETED means the whole process finished.
    private static final List<String> STAGES = List.of("submitProposal", "reviewProposal", "reviseProposal",
            "advisorSignature", "submitSignedProposal", "facultyFinalApproval", "registerThesis", "confirmGuidance",
            "midtermReport", "reviewMidterm", "finalReport", "advisorFinalReview", "submitFaculty",
            "plagiarismCheck", "reviseFinalReport", "scheduleDefense", "COMPLETED");

    private final JdbcTemplate jdbc;
    private final CoreWorkflowService core;
    private final UserRepository users;
    private final RoleRepository roles;
    private final UserRoleRepository userRoles;
    private final ThesisRepository theses;
    private final RuntimeService runtime;
    private final TaskService tasks;
    private final AuditLogService audit;
    private final PasswordEncoder passwordEncoder;
    private final ObjectMapper objectMapper;

    @Value("${app.lecturer-seed.password:admin123}")
    private String seedPassword;

    @Transactional
    public void apply() throws Exception {
        jdbc.execute("SELECT pg_advisory_xact_lock(20261007, 26)");
        extendSchedule();
        for (String[] set : DATASETS) if (!seeded(set[0])) seedDataset(set[0], set[1]);
    }

    private void seedDataset(String marker, String resource) throws Exception {
        var rounds = jdbc.queryForList("SELECT id, workflow_definition_id FROM thesis_rounds WHERE code=?", ROUND_CODE);
        if (rounds.isEmpty() || rounds.get(0).get("workflow_definition_id") == null || userOrNull("khoa") == null) {
            log.warn("Book2 demo skipped: round {} (with a workflow) or account 'khoa' is missing", ROUND_CODE);
            return;
        }
        String roundId = (String) rounds.get(0).get("id");
        String definitionId = (String) rounds.get(0).get("workflow_definition_id");
        String templateId = jdbc.queryForObject(
                "SELECT id FROM workflow_templates WHERE process_definition_id=?", String.class, definitionId);
        var steps = core.steps(templateId).stream()
                .collect(Collectors.toMap(s -> (String) s.get("step_key"), Function.identity()));

        JsonNode data = objectMapper.readTree(new ClassPathResource(resource).getInputStream());
        String hash = passwordEncoder.encode(seedPassword);
        Map<String, User> lecturers = new HashMap<>();
        for (JsonNode l : data.get("lecturers")) {
            String email = l.get("email").asText();
            User lecturer = ensureUser(email.substring(0, email.indexOf('@')), email, l.get("name").asText(), "LECTURER", hash);
            if (lecturer == null) continue;
            lecturers.put(email, lecturer);
            jdbc.update("""
                    INSERT INTO round_lecturers(id, round_id, lecturer_id, orientation, active) VALUES (?,?,?,?,true)
                    ON CONFLICT (round_id, lecturer_id) DO NOTHING""",
                    UUID.randomUUID().toString(), roundId, lecturer.getId(), "Đồ án tốt nghiệp");
        }
        for (JsonNode s : data.get("testStudents")) {
            String username = s.get("username").asText();
            ensureUser(username, username + "@gm.uit.edu.vn", s.get("name").asText(), "STUDENT", hash);
        }

        int created = 0, index = jdbc.queryForObject("SELECT count(*) FROM members WHERE thesis_round_id=?", Integer.class, roundId);
        for (JsonNode item : data.get("theses")) {
            User lecturer = lecturers.get(item.get("lecturer").asText());
            if (lecturer == null) continue;
            var members = new ArrayList<User>();
            for (JsonNode s : item.get("students")) {
                String mssv = s.get("mssv").asText();
                User student = ensureUser(mssv, mssv + "@gm.uit.edu.vn", s.get("name").asText(), "STUDENT", hash);
                if (student != null && !inRound(roundId, student)) members.add(student);
            }
            if (members.isEmpty()) continue;
            seedThesis(roundId, definitionId, steps, item, members, lecturer, STAGES.get((index++ * 7) % STAGES.size()), index);
            created++;
        }

        int topics = 0;
        for (JsonNode item : data.get("topics")) {
            User lecturer = lecturers.get(item.get("lecturer").asText());
            if (lecturer == null) continue;
            Integer exists = jdbc.queryForObject("SELECT count(*) FROM lecturer_topics WHERE lecturer_id=? AND title=?",
                    Integer.class, lecturer.getId(), item.get("title").asText());
            if (exists != null && exists > 0) continue;
            jdbc.update("""
                    INSERT INTO lecturer_topics(id, lecturer_id, title, description, requirements, max_students, sort_order, created_by, last_modified_by)
                    VALUES (?,?,?,?,'',2,0,?,?)""", UUID.randomUUID().toString(), lecturer.getId(),
                    item.get("title").asText(), item.get("description").asText(), lecturer.getId(), lecturer.getId());
            topics++;
        }
        jdbc.update("INSERT INTO app_seed_versions(version) VALUES (?)", marker);
        log.info("Book2 demo seeded: {} theses, {} unassigned topics", created, topics);
    }

    private void extendSchedule() {
        if (seeded(EXTEND_MARKER)) return;
        String end = "2027-02-28 23:59:59+07";
        jdbc.update("UPDATE thesis_rounds SET registration_closes_at=?::timestamptz, last_modified_date=now() WHERE code=?", end, ROUND_CODE);
        jdbc.update("UPDATE semesters SET ends_on=DATE '2027-02-28' WHERE id=(SELECT semester_id FROM thesis_rounds WHERE code=?)", ROUND_CODE);
        jdbc.update("UPDATE round_step_windows SET closes_at=?::timestamptz WHERE round_id=(SELECT id FROM thesis_rounds WHERE code=?)",
                end, ROUND_CODE);
        jdbc.update("INSERT INTO app_seed_versions(version) VALUES (?)", EXTEND_MARKER);
    }

    private void seedThesis(String roundId, String definitionId, Map<String, Map<String, Object>> steps, JsonNode item,
                            List<User> members, User lecturer, String target, int seq) {
        User student = members.get(0);
        Thesis thesis = new Thesis();
        thesis.setTitle(item.get("title").asText());
        String desc = item.get("description").asText();
        thesis.setDescription(desc.isBlank() ? item.get("title").asText() : desc);
        thesis.setStudent(student);
        thesis.setLecturer(lecturer);
        thesis.setPhaseId(roundId);
        thesis = theses.saveAndFlush(thesis);
        for (User member : members) {
            jdbc.update("INSERT INTO members(thesis_id,user_id,thesis_round_id) VALUES(?,?,?)",
                    thesis.getId(), member.getId(), roundId);
        }
        var instance = runtime.startProcessInstanceById(definitionId, thesis.getId(), Map.of(
                "thesisId", thesis.getId(), "studentId", student.getId(),
                "studentIds", members.stream().map(User::getId).collect(Collectors.joining(",")),
                "lecturerId", lecturer.getId(), "studentEmail", student.getEmail()));
        thesis.setProcessInstanceId(instance.getId());
        theses.saveAndFlush(thesis);
        audit.record(instance.getId(), student, "DEMO_CREATE", "submitProposal", Map.of("title", thesis.getTitle(), "demo", true));

        // A thesis parked at reviseProposal was rejected once by the faculty.
        boolean rejectOnce = "reviseProposal".equals(target);
        for (int count = 0; count < 40; count++) {
            Task task = tasks.createTaskQuery().processInstanceId(instance.getId()).singleResult();
            if (task == null) {
                thesis.setCurrentStatus("COMPLETED");
                theses.saveAndFlush(thesis);
                return;
            }
            String key = task.getTaskDefinitionKey();
            if (key.equals(target) && !rejectOnce) {
                if (seq % 9 == 0) tasks.setDueDate(task.getId(), Date.from(Instant.now().minus(3, ChronoUnit.DAYS)));
                thesis.setCurrentStatus(key);
                theses.saveAndFlush(thesis);
                return;
            }
            boolean approved = !(rejectOnce && "reviewProposal".equals(key));
            completeTask(thesis, task, steps.get(key), approved);
            if (!approved) rejectOnce = false;
        }
        throw new IllegalStateException("Book2 workflow did not reach " + target);
    }

    private void completeTask(Thesis thesis, Task task, Map<String, Object> step, boolean approved) {
        if (step == null) throw new IllegalStateException("Missing workflow step: " + task.getTaskDefinitionKey());
        String key = task.getTaskDefinitionKey();
        User actor = switch ((String) step.get("assignee_role")) {
            case "STUDENT" -> thesis.getStudent();
            case "LECTURER" -> thesis.getLecturer();
            default -> userOrNull("khoa");
        };
        String content = thesis.getTitle() + "\n\n" + thesis.getDescription() + "\n\nNội dung minh họa cho bước " + step.get("label") + ".";
        String comment = approved ? "Đã kiểm tra " + step.get("label") + ". Nội dung đáp ứng yêu cầu; đồng ý chuyển bước."
                : "Cần làm rõ phạm vi dữ liệu, bổ sung tiêu chí đánh giá và kế hoạch thực hiện theo tuần. Vui lòng sửa và nộp lại đề cương.";
        if ("SUBMIT".equals(step.get("kind"))) {
            jdbc.update("INSERT INTO thesis_submissions(id,thesis_id,step_key,submitted_by,content) VALUES(?,?,?,?,?)",
                    UUID.randomUUID().toString(), thesis.getId(), key, actor.getId(), content);
        } else if ("REVIEW".equals(step.get("kind"))) {
            jdbc.update("INSERT INTO thesis_feedback(id,thesis_id,step_key,reviewer_id,approved,comment) VALUES(?,?,?,?,?,?)",
                    UUID.randomUUID().toString(), thesis.getId(), key, actor.getId(), approved, comment);
        }
        if ("confirmGuidance".equals(key)) {
            thesis.setGuidanceApproved(approved);
            thesis.setGuidanceRespondedAt(LocalDateTime.now());
            thesis.setGuidanceComment(comment);
        }
        if ("scheduleDefense".equals(key)) {
            var defenseAt = OffsetDateTime.now(ZONE).plusDays(14).withHour(8).withMinute(30).withSecond(0).withNano(0);
            jdbc.update("INSERT INTO defense_schedules(id,thesis_id,defense_at,room,council_name,notes,published_by) VALUES(?,?,?,?,?,?,?)",
                    UUID.randomUUID().toString(), thesis.getId(), defenseAt, "Phòng B.203",
                    "Hội đồng ĐATN - Công nghệ Thông tin", "Lịch minh họa: trình bày 15 phút, hỏi đáp 10 phút.", actor.getId());
        }
        tasks.setAssignee(task.getId(), actor.getId());
        tasks.complete(task.getId(), Map.of("approved", approved, "comment", comment, "content", content));
        audit.record(thesis.getProcessInstanceId(), actor, "DEMO_COMPLETE_TASK", key,
                Map.of("demo", true, "approved", approved, "comment", comment));
    }

    private User ensureUser(String username, String email, String fullName, String type, String hash) {
        User user = userOrNull(username);
        if (user == null) {
            if (users.existsByEmail(email)) {
                log.warn("Book2 demo: bỏ qua {} vì email {} đã thuộc tài khoản khác", username, email);
                return null;
            }
            user = new User();
            user.setUsername(username); user.setEmail(email); user.setFullName(fullName);
            user.setPasswordHash(hash); user.setUserType(type); user.setStatus("ACTIVE");
            user = users.saveAndFlush(user);
        }
        Role role = roles.findByRoleCode(type).orElseThrow();
        if (!userRoles.existsByUserIdAndRoleId(user.getId(), role.getId())) {
            UserRole ur = new UserRole();
            ur.setUserId(user.getId()); ur.setRoleId(role.getId()); ur.setThesisRoundId(null);
            userRoles.save(ur);
        }
        return user;
    }

    private boolean inRound(String roundId, User user) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM members WHERE thesis_round_id=? AND user_id=?)", Boolean.class, roundId, user.getId()));
    }

    private boolean seeded(String marker) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM app_seed_versions WHERE version=?)", Boolean.class, marker));
    }

    private User userOrNull(String username) {
        return users.findByUsername(username).orElse(null);
    }
}
