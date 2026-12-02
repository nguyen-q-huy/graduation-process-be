package com.example.graduationprocessbe.service.impl;

import com.example.graduationprocessbe.dto.request.CreateThesisRequest;
import com.example.graduationprocessbe.dto.response.TaskResponse;
import com.example.graduationprocessbe.entity.Thesis;
import com.example.graduationprocessbe.entity.User;
import com.example.graduationprocessbe.exception.ResourceNotFoundException;
import com.example.graduationprocessbe.mapper.ThesisMapper;
import com.example.graduationprocessbe.repository.ThesisRepository;
import com.example.graduationprocessbe.repository.UserRepository;
import com.example.graduationprocessbe.service.AuditLogService;
import com.example.graduationprocessbe.service.CurrentUserService;
import com.example.graduationprocessbe.service.NotificationService;
import com.example.graduationprocessbe.service.NotificationService.Notice;
import com.example.graduationprocessbe.service.PermissionGuard;
import com.example.graduationprocessbe.service.WorkflowPresentationService;
import org.flowable.engine.RuntimeService;
import org.flowable.engine.TaskService;
import org.flowable.engine.runtime.ProcessInstance;
import org.flowable.identitylink.api.IdentityLink;
import org.flowable.task.api.Task;
import org.flowable.task.api.TaskQuery;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import tools.jackson.databind.json.JsonMapper;

import java.sql.Timestamp;
import java.time.OffsetDateTime;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("ThesisProcessServiceImpl - các nhánh bổ sung")
class ThesisProcessServiceImplMoreTest {

    private static final String ROUND = "round-1";
    private static final String PROCESS = "proc-1";
    private static final String PNG = "data:image/png;base64,AAAA";

    @Mock private ThesisRepository thesisRepository;
    @Mock private UserRepository userRepository;
    @Mock private ThesisMapper thesisMapper;
    @Mock private RuntimeService runtimeService;
    @Mock private TaskService taskService;
    @Mock private AuditLogService auditLogService;
    @Mock private CurrentUserService currentUserService;
    @Mock private JdbcTemplate jdbc;
    @Mock private PermissionGuard permissionGuard;
    @Mock private WorkflowPresentationService presentation;
    @Mock private NotificationService notifications;
    @Spy private JsonMapper jsonMapper = JsonMapper.builder().build();
    @InjectMocks private ThesisProcessServiceImpl service;

    @org.mockito.Captor private ArgumentCaptor<Map<String, Object>> varsCaptor;
    private TaskQuery taskQuery;
    private User student;
    private User student2;
    private User lecturer;
    private User staff;
    private Thesis thesis;

    @BeforeEach
    void setUp() {
        student = user("student-1", "STUDENT");
        student2 = user("student-2", "STUDENT");
        lecturer = user("lect-1", "LECTURER");
        staff = user("staff-1", "FACULTY_STAFF");
        thesis = new Thesis();
        thesis.setId("thesis-1");
        thesis.setTitle("Hệ thống quản lý đồ án");
        thesis.setTitleEn("Thesis management system");
        thesis.setStudent(student);
        thesis.setLecturer(lecturer);
        thesis.setPhaseId(ROUND);
        thesis.setProcessInstanceId(PROCESS);

        taskQuery = mock(TaskQuery.class, RETURNS_SELF);
        when(taskService.createTaskQuery()).thenReturn(taskQuery);
        when(permissionGuard.allowed(anyString(), any())).thenReturn(true);
        when(thesisRepository.save(any(Thesis.class))).thenAnswer(inv -> inv.getArgument(0));
        when(thesisRepository.saveAndFlush(any(Thesis.class))).thenAnswer(inv -> {
            Thesis saved = inv.getArgument(0);
            saved.setId("thesis-1");
            return saved;
        });
        when(thesisRepository.findByProcessInstanceId(PROCESS)).thenReturn(Optional.of(thesis));
        when(thesisRepository.findById("thesis-1")).thenReturn(Optional.of(thesis));
        when(userRepository.findById("student-1")).thenReturn(Optional.of(student));
        when(userRepository.findById("student-2")).thenReturn(Optional.of(student2));
        when(userRepository.findById("lect-1")).thenReturn(Optional.of(lecturer));
        stubObject("SELECT phase_id FROM theses", String.class, ROUND);
        stubObject("SELECT name FROM thesis_rounds", String.class, "Đợt 1");
        stubStrings("UNION SELECT lecturer_id", List.of("student-1", "lect-1"));
        when(currentUserService.getCurrentUser()).thenReturn(Optional.of(student));
    }

    // ---------------------------------------------------------------- helpers

    private static User user(String id, String type) {
        User u = new User();
        u.setId(id);
        u.setUserType(type);
        u.setStatus("ACTIVE");
        u.setFullName(id);
        u.setEmail(id + "@example.com");
        return u;
    }

    private static Map<String, Object> row(Object... kv) {
        Map<String, Object> m = new HashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }

    private void stubMaps(String fragment, List<Map<String, Object>> rows) {
        lenient().when(jdbc.queryForList(contains(fragment), any(Object[].class))).thenReturn(rows);
    }

    private void stubStrings(String fragment, List<String> rows) {
        lenient().when(jdbc.queryForList(contains(fragment), eq(String.class), any(Object[].class))).thenReturn(rows);
    }

    private <T> void stubObject(String fragment, Class<T> type, T value) {
        lenient().when(jdbc.queryForObject(contains(fragment), eq(type), any(Object[].class))).thenReturn(value);
    }

    private Task task(String id, String key, String assignee) {
        Task task = mock(Task.class);
        when(task.getId()).thenReturn(id);
        when(task.getName()).thenReturn("Bước " + key);
        when(task.getTaskDefinitionKey()).thenReturn(key);
        when(task.getAssignee()).thenReturn(assignee);
        when(task.getProcessInstanceId()).thenReturn(PROCESS);
        when(task.getProcessDefinitionId()).thenReturn("def-1");
        return task;
    }

    private Task givenTask(String key, String kind, String assignee, User actor) {
        Task task = task("task-1", key, assignee);
        when(taskQuery.singleResult()).thenReturn(task);
        when(currentUserService.getCurrentUser()).thenReturn(Optional.of(actor));
        stubMaps("SELECT ws.kind", List.of(row("kind", kind)));
        return task;
    }

    private Task givenNextTask(String key, String assignee) {
        Task next = task("task-next", key, assignee);
        when(taskQuery.list()).thenReturn(List.of(next));
        return next;
    }

    private static IdentityLink userLink(String userId) {
        IdentityLink l = mock(IdentityLink.class);
        when(l.getUserId()).thenReturn(userId);
        return l;
    }

    private static IdentityLink groupLink(String group) {
        IdentityLink l = mock(IdentityLink.class);
        when(l.getGroupId()).thenReturn(group);
        return l;
    }

    private void givenSettings(String json) {
        stubStrings("SELECT CAST(ws.config AS text)", List.of(json));
    }

    private static Map<String, Object> map(Object... kv) {
        return row(kv);
    }

    // ---------------------------------------------------------------- createThesis

    @Nested
    @DisplayName("createThesis - các nhánh còn lại")
    class CreateThesis {
        private CreateThesisRequest request;

        @BeforeEach
        void init() {
            request = new CreateThesisRequest();
            request.setTitle("Tên");
            request.setTitleEn(" English ");
            request.setStudentId("student-1");
            request.setLecturerId("lect-1");
            request.setPhaseId(ROUND);
            stubMaps("FROM thesis_rounds WHERE id=? AND active=true", List.of(row(
                    "registration_opens_at", Timestamp.from(OffsetDateTime.now().minusDays(1).toInstant()),
                    "registration_closes_at", Timestamp.from(OffsetDateTime.now().plusDays(1).toInstant()))));
            stubObject("FROM round_lecturers", Integer.class, 1);
            stubObject("FROM theses WHERE phase_id", Integer.class, 0);
            stubObject("FROM members WHERE thesis_round_id", Integer.class, 0);
            stubMaps("SELECT workflow_definition_id", List.of(row("workflow_definition_id", "def-1")));
            stubStrings("ORDER BY user_id", List.of("student-1", "student-2"));
            ProcessInstance instance = mock(ProcessInstance.class);
            when(instance.getId()).thenReturn(PROCESS);
            when(runtimeService.startProcessInstanceById(anyString(), anyString(), anyMap())).thenReturn(instance);
            Task first = task("task-first", "submitProposal", null);
            when(taskQuery.singleResult()).thenReturn(first);
        }

        private String error() {
            return assertThrows(IllegalArgumentException.class, () -> service.createThesis(request)).getMessage();
        }

        @Test
        @DisplayName("Chưa đăng nhập thì bị từ chối")
        void anonymous() {
            when(currentUserService.getCurrentUser()).thenReturn(Optional.empty());
            assertThrows(AccessDeniedException.class, () -> service.createThesis(request));
        }

        @Test
        @DisplayName("Giảng viên không tồn tại thì ResourceNotFound")
        void lecturerMissing() {
            when(userRepository.findById("lect-1")).thenReturn(Optional.empty());
            assertThrows(ResourceNotFoundException.class, () -> service.createThesis(request));
        }

        @Test
        @DisplayName("Đợt thiếu mốc đăng ký")
        void missingWindow() {
            stubMaps("FROM thesis_rounds WHERE id=? AND active=true", List.of(row("registration_opens_at", null, "registration_closes_at", null)));
            assertThat(error()).contains("đủ mốc");
        }

        @Test
        @DisplayName("Sinh viên đã nằm trong nhóm khác")
        void alreadyMember() {
            stubObject("FROM members WHERE thesis_round_id", Integer.class, 1);
            assertThat(error()).contains("nhóm khác");
        }

        @Test
        @DisplayName("Bạn cùng nhóm không hợp lệ (trùng, không phải SV, không hoạt động)")
        void invalidPartner() {
            request.setPartnerStudentId("student-1");
            assertThat(error()).contains("không hợp lệ");
            request.setPartnerStudentId("lect-1");
            assertThat(error()).contains("không hợp lệ");
            student2.setStatus("INACTIVE");
            request.setPartnerStudentId("student-2");
            assertThat(error()).contains("không hợp lệ");
        }

        @Test
        @DisplayName("Bạn cùng nhóm đã có đề tài")
        void partnerAlreadyUsed() {
            request.setPartnerStudentId("student-2");
            when(jdbc.queryForObject(contains("FROM members WHERE thesis_round_id"), eq(Integer.class), any(Object[].class)))
                    .thenReturn(0, 1);
            assertThat(error()).contains("cùng nhóm đã có đề tài");
        }

        @Test
        @DisplayName("Thành công với bạn cùng nhóm: ghi 2 thành viên và nội dung đề cương mặc định")
        void withPartner() {
            request.setPartnerStudentId("student-2");
            request.setProposalContent(" ");
            givenNextTask("reviewProposal", "lect-1");
            service.createThesis(request);
            verify(jdbc, org.mockito.Mockito.times(2)).update(contains("INSERT INTO members"), any(Object[].class));
            ArgumentCaptor<Thesis> saved = ArgumentCaptor.forClass(Thesis.class);
            verify(thesisRepository, org.mockito.Mockito.atLeastOnce()).saveAndFlush(saved.capture());
            assertThat(saved.getValue().getDescription()).isEqualTo("<p></p>");
            assertThat(saved.getValue().getTitleEn()).isEqualTo("English");
        }

        @Test
        @DisplayName("Nội dung đề cương được trim; form bắt buộc thiếu thì lỗi, đủ thì lưu")
        void formData() {
            request.setProposalContent("  <p>x</p> ");
            givenSettings("{\"fields\":[{\"tag\":\"extra\",\"required\":true,\"label\":\"Phụ\"},{\"tag\":\"title\",\"required\":true},"
                    + "{\"tag\":\"f\",\"required\":true,\"type\":\"file\"},{\"tag\":\"\",\"required\":true},{\"tag\":\"opt\"}]}");
            assertThat(error()).contains("Cần nhập: Phụ");
            request.setFormData(map("extra", " "));
            assertThat(error()).contains("Cần nhập: Phụ");
            request.setFormData(map("extra", List.of()));
            assertThat(error()).contains("Cần nhập: Phụ");
            request.setFormData(map("extra", "có"));
            givenNextTask("reviewProposal", null);
            service.createThesis(request);
            verify(jdbc).update(contains("INSERT INTO thesis_submissions"), any(Object[].class));
        }

        @Test
        @DisplayName("Dữ liệu biểu mẫu quá lớn bị từ chối")
        void formTooLarge() {
            request.setFormData(map("big", "x".repeat(200_001)));
            assertThat(error()).contains("quá lớn");
        }

        @Test
        @DisplayName("Config hỏng thì bỏ qua cài đặt")
        void brokenSettings() {
            givenSettings("{not json");
            givenNextTask("reviewProposal", null);
            service.createThesis(request);
            verify(taskService).complete(eq("task-first"), anyMap());
        }
    }

    // ---------------------------------------------------------------- submitProposal / confirmGuidance

    @Nested
    @DisplayName("submitProposal và confirmGuidance")
    class ProposalAndGuidance {

        @Test
        @DisplayName("submitProposal: chưa có quy trình hoặc không chờ nộp đề cương")
        void submitProposalErrors() {
            thesis.setProcessInstanceId(null);
            assertThrows(IllegalArgumentException.class, () -> service.submitProposal("thesis-1", "x"));
            thesis.setProcessInstanceId(PROCESS);
            when(taskQuery.singleResult()).thenReturn(null);
            assertThat(assertThrows(IllegalArgumentException.class, () -> service.submitProposal("thesis-1", "x")).getMessage())
                    .contains("không chờ nộp");
        }

        @Test
        @DisplayName("submitProposal: người lạ không xem được hồ sơ")
        void submitProposalDenied() {
            when(currentUserService.getCurrentUser()).thenReturn(Optional.of(user("stranger", "STUDENT")));
            assertThrows(AccessDeniedException.class, () -> service.submitProposal("thesis-1", "x"));
        }

        @Test
        @DisplayName("submitProposal thành công: hoàn thành task nộp đề cương")
        void submitProposalOk() {
            givenTask("submitProposal", "SUBMIT", "student-1", student);
            givenNextTask("reviewProposal", "lect-1");
            service.submitProposal("thesis-1", "<p>nội dung</p>");
            verify(taskService).complete(eq("task-1"), anyMap());
            verify(jdbc).update(contains("INSERT INTO thesis_submissions"), any(Object[].class));
        }

        @Test
        @DisplayName("confirmGuidance: không phải GV được chọn, chưa tới bước")
        void confirmGuidanceDenied() {
            when(currentUserService.getCurrentUser()).thenReturn(Optional.of(student));
            assertThrows(AccessDeniedException.class, () -> service.confirmGuidance("thesis-1", true, "ok"));
            when(currentUserService.getCurrentUser()).thenReturn(Optional.of(user("lect-2", "LECTURER")));
            assertThrows(AccessDeniedException.class, () -> service.confirmGuidance("thesis-1", true, "ok"));
            when(currentUserService.getCurrentUser()).thenReturn(Optional.empty());
            assertThrows(AccessDeniedException.class, () -> service.confirmGuidance("thesis-1", true, "ok"));
            when(currentUserService.getCurrentUser()).thenReturn(Optional.of(lecturer));
            when(taskQuery.singleResult()).thenReturn(null);
            assertThat(assertThrows(IllegalArgumentException.class, () -> service.confirmGuidance("thesis-1", true, "ok")).getMessage())
                    .contains("chưa đến bước");
            thesis.setProcessInstanceId(null);
            assertThrows(IllegalArgumentException.class, () -> service.confirmGuidance("thesis-1", true, "ok"));
        }

        @Test
        @DisplayName("confirmGuidance: nhận xét quá dài / từ chối không lý do")
        void confirmGuidanceValidation() {
            Task t = task("task-1", "confirmGuidance", "lect-1");
            when(taskQuery.singleResult()).thenReturn(t);
            when(currentUserService.getCurrentUser()).thenReturn(Optional.of(lecturer));
            assertThat(assertThrows(IllegalArgumentException.class, () -> service.confirmGuidance("thesis-1", true, "x".repeat(2001))).getMessage())
                    .contains("2000");
            assertThat(assertThrows(IllegalArgumentException.class, () -> service.confirmGuidance("thesis-1", false, " ")).getMessage())
                    .contains("lý do");
            assertThrows(IllegalArgumentException.class, () -> service.confirmGuidance("thesis-1", false, null));
        }

        @Test
        @DisplayName("confirmGuidance: nhận việc rồi hoàn thành, ghi nhận phản hồi hướng dẫn")
        void confirmGuidanceOk() {
            Task t = task("task-1", "confirmGuidance", null);
            when(t.getAssignee()).thenReturn(null, "lect-1");
            when(taskQuery.singleResult()).thenReturn(t);
            when(currentUserService.getCurrentUser()).thenReturn(Optional.of(lecturer));
            stubMaps("SELECT ws.kind", List.of(row("kind", "REVIEW")));
            service.confirmGuidance("thesis-1", true, " đồng ý ");
            verify(taskService).claim("task-1", "lect-1");
            assertThat(thesis.getGuidanceApproved()).isTrue();
            assertThat(thesis.getGuidanceComment()).isEqualTo("đồng ý");
            verify(taskService).complete(eq("task-1"), anyMap());
        }
    }

    // ---------------------------------------------------------------- chữ ký đề cương

    @Nested
    @DisplayName("Chữ ký đề cương")
    class Signatures {
        @BeforeEach
        void init() {
            thesis.setCurrentStatus("submitSignedProposal");
            stubStrings("ORDER BY user_id", List.of("student-1", "student-2"));
            lenient().when(jdbc.queryForObject(contains("explanation IS NOT NULL"), eq(Boolean.class), any(Object[].class))).thenReturn(true);
            stubObject("SELECT full_name FROM users", String.class, "Tên SV");
        }

        @Test
        @DisplayName("signProposal: sai bước, không thuộc người ký, chữ ký sai định dạng")
        void invalid() {
            thesis.setCurrentStatus("other");
            assertThat(assertThrows(IllegalArgumentException.class, () -> service.signProposal("thesis-1", PNG)).getMessage()).contains("chưa ở bước ký");
            thesis.setCurrentStatus("submitSignedProposal");
            when(currentUserService.getCurrentUser()).thenReturn(Optional.of(lecturer));
            assertThrows(AccessDeniedException.class, () -> service.signProposal("thesis-1", PNG));
            when(currentUserService.getCurrentUser()).thenReturn(Optional.empty());
            assertThrows(AccessDeniedException.class, () -> service.signProposal("thesis-1", PNG));
            when(currentUserService.getCurrentUser()).thenReturn(Optional.of(student));
            assertThrows(IllegalArgumentException.class, () -> service.signProposal("thesis-1", null));
            assertThrows(IllegalArgumentException.class, () -> service.signProposal("thesis-1", "abc"));
            assertThrows(IllegalArgumentException.class, () -> service.signProposal("thesis-1", PNG + "x".repeat(400_000)));
        }

        @Test
        @DisplayName("signProposal: lưu chữ ký và trả danh sách người ký (chỉ thấy chữ ký của mình)")
        void ok() {
            stubStrings("SELECT signature FROM thesis_proposal_signatures", List.of(PNG));
            var result = service.signProposal("thesis-1", PNG);
            verify(jdbc).update(contains("INSERT INTO thesis_proposal_signatures"), any(Object[].class));
            assertThat(result).hasSize(2);
            assertThat(result.get(0)).containsEntry("userId", "student-1").containsEntry("signed", true).containsEntry("signature", PNG);
            assertThat(result.get(1)).containsEntry("userId", "student-2").containsEntry("signature", null);
        }

        @Test
        @DisplayName("proposalSignatures: không có chữ ký, không có giải trình thì chỉ SV đăng ký")
        void unsigned() {
            lenient().when(jdbc.queryForObject(contains("explanation IS NOT NULL"), eq(Boolean.class), any(Object[].class))).thenReturn(false);
            var result = service.proposalSignatures("thesis-1");
            assertThat(result).hasSize(1);
            assertThat(result.get(0)).containsEntry("signed", false);
            when(currentUserService.getCurrentUser()).thenReturn(Optional.empty());
            assertThrows(AccessDeniedException.class, () -> service.proposalSignatures("thesis-1"));
        }
    }

    // ---------------------------------------------------------------- resubmitRegistration

    @Nested
    @DisplayName("resubmitRegistration")
    class Resubmit {
        @Test
        @DisplayName("Chỉ SV đăng ký được gửi lại; phải đang chờ bước registerThesis")
        void denied() {
            when(currentUserService.getCurrentUser()).thenReturn(Optional.of(student2));
            assertThrows(AccessDeniedException.class, () -> service.resubmitRegistration("thesis-1"));
            when(currentUserService.getCurrentUser()).thenReturn(Optional.empty());
            assertThrows(AccessDeniedException.class, () -> service.resubmitRegistration("thesis-1"));
            when(currentUserService.getCurrentUser()).thenReturn(Optional.of(student));
            when(taskQuery.singleResult()).thenReturn(null);
            assertThrows(IllegalArgumentException.class, () -> service.resubmitRegistration("thesis-1"));
            thesis.setProcessInstanceId(null);
            assertThrows(IllegalArgumentException.class, () -> service.resubmitRegistration("thesis-1"));
        }

        @Test
        @DisplayName("Giảng viên không còn hoạt động / chưa tham gia đợt")
        void lecturerUnavailable() {
            Task t = task("task-1", "registerThesis", "student-1");
            when(taskQuery.singleResult()).thenReturn(t);
            stubObject("FROM round_lecturers", Integer.class, 0);
            assertThat(assertThrows(IllegalArgumentException.class, () -> service.resubmitRegistration("thesis-1")).getMessage()).contains("ngừng hoạt động");
            stubObject("FROM round_lecturers", Integer.class, null);
            assertThrows(IllegalArgumentException.class, () -> service.resubmitRegistration("thesis-1"));
            stubObject("FROM round_lecturers", Integer.class, 1);
            lecturer.setStatus("INACTIVE");
            assertThrows(IllegalArgumentException.class, () -> service.resubmitRegistration("thesis-1"));
        }

        @Test
        @DisplayName("Thành công: nhận task, reset xác nhận hướng dẫn, hoàn thành task")
        void ok() {
            Task t = task("task-1", "registerThesis", null);
            when(taskQuery.singleResult()).thenReturn(t);
            stubObject("FROM round_lecturers", Integer.class, 1);
            thesis.setGuidanceApproved(true);
            givenNextTask("confirmGuidance", "lect-1");
            service.resubmitRegistration("thesis-1");
            verify(taskService).claim("task-1", "student-1");
            verify(taskService).complete("task-1");
            verify(runtimeService).setVariable(PROCESS, "lecturerId", "lect-1");
            assertThat(thesis.getGuidanceApproved()).isNull();
            assertThat(thesis.getCurrentStatus()).isEqualTo("confirmGuidance");
        }
    }

    // ---------------------------------------------------------------- xem hồ sơ

    @Nested
    @DisplayName("getThesis / getThesisTasks / authorizeThesis")
    class ViewThesis {
        @Test
        @DisplayName("Các đối tượng được xem hồ sơ")
        void allowed() {
            for (User u : List.of(student, lecturer, user("admin", "ADMIN"))) {
                when(currentUserService.getCurrentUser()).thenReturn(Optional.of(u));
                service.getThesis("thesis-1");
            }
            when(currentUserService.getCurrentUser()).thenReturn(Optional.of(staff));
            stubObject("FROM user_roles ur", Integer.class, 1);
            service.getThesis("thesis-1");
            verify(presentation, org.mockito.Mockito.times(4)).describe(any(), any());
        }

        @Test
        @DisplayName("Thành viên nhóm xem được, người khác bị từ chối, thiếu hồ sơ -> not found")
        void memberAndDenied() {
            User other = user("other", "STUDENT");
            when(currentUserService.getCurrentUser()).thenReturn(Optional.of(other));
            stubObject("FROM user_roles ur", Integer.class, 0);
            stubObject("FROM members WHERE thesis_id", Integer.class, 1);
            service.getThesis("thesis-1");
            stubObject("FROM members WHERE thesis_id", Integer.class, null);
            assertThrows(AccessDeniedException.class, () -> service.getThesis("thesis-1"));
            stubObject("FROM user_roles ur", Integer.class, null);
            assertThrows(AccessDeniedException.class, () -> service.getThesis("thesis-1"));
            assertThrows(ResourceNotFoundException.class, () -> service.getThesis("nope"));
        }

        @Test
        @DisplayName("getThesisTasks: chưa có quy trình thì rỗng, có thì trả task đã dựng đầy đủ")
        void tasks() {
            thesis.setProcessInstanceId(null);
            assertThat(service.getThesisTasks("thesis-1")).isEmpty();
            thesis.setProcessInstanceId(PROCESS);
            Task t = task("task-1", "reviewProposal", "student-1");
            when(taskQuery.list()).thenReturn(List.of(t));
            assertThat(service.getThesisTasks("thesis-1")).hasSize(1);
        }
    }

    // ---------------------------------------------------------------- toTaskResponse / getTask

    @Nested
    @DisplayName("getTask / toTaskResponse")
    class TaskResponses {
        private Task full(String assignee) {
            Task t = task("task-1", "reviewProposal", assignee);
            when(t.getCreateTime()).thenReturn(new Date());
            when(t.getDueDate()).thenReturn(new Date());
            when(taskQuery.singleResult()).thenReturn(t);
            return t;
        }

        @Test
        @DisplayName("Dựng đầy đủ thông tin: loại, cấu hình, giai đoạn, đề tài, tên người nhận, quyền")
        void fullResponse() {
            Task t = full("student-1");
            stubStrings("SELECT ws.kind", List.of("REVIEW"));
            givenSettings("{\"a\":1}");
            stubStrings("SELECT coalesce(ws.phase", List.of("APPROVAL"));
            stubMaps("SELECT t.id,t.title", List.of(row("id", "thesis-1", "title", "Tên", "student_name", "SV A")));
            stubStrings("SELECT full_name FROM users WHERE id", List.of("SV A"));
            TaskResponse r = service.getTask("task-1");
            assertThat(r.getKind()).isEqualTo("REVIEW");
            assertThat(r.getStepConfig()).contains("\"a\"");
            assertThat(r.getPhase()).isEqualTo("APPROVAL");
            assertThat(r.getThesisId()).isEqualTo("thesis-1");
            assertThat(r.getStudentName()).isEqualTo("SV A");
            assertThat(r.getAssigneeName()).isEqualTo("SV A");
            assertThat(r.getDueDate()).isNotNull();
            assertThat(r.isCanComplete()).isTrue();
            assertThat(r.isCanClaim()).isFalse();
            verify(t, org.mockito.Mockito.atLeastOnce()).getCreateTime();
        }

        @Test
        @DisplayName("Task trống thông tin phụ và chưa có người nhận thì có thể claim")
        void minimalResponse() {
            full(null);
            Task minimal = task("task-1", "reviewProposal", null);
            when(taskQuery.singleResult()).thenReturn(minimal);
            IdentityLink studentLink = userLink("student-1");
            when(taskService.getIdentityLinksForTask("task-1")).thenReturn(List.of(studentLink));
            TaskResponse r = service.getTask("task-1");
            assertThat(r.getKind()).isNull();
            assertThat(r.isCanClaim()).isTrue();
        }

        @Test
        @DisplayName("Thành viên bị khóa: ghi tên trưởng nhóm, không claim/complete")
        void locked() {
            Task t = full("student-2");
            when(currentUserService.getCurrentUser()).thenReturn(Optional.of(student));
            stubObject("m.locked=true", Integer.class, 1);
            stubStrings("SELECT u.full_name FROM theses t", List.of("Trưởng nhóm A"));
            when(runtimeService.getVariable(PROCESS, "studentIds")).thenReturn("student-1,student-2");
            when(taskService.getIdentityLinksForTask("task-1")).thenReturn(List.of());
            TaskResponse r = service.getTask("task-1");
            assertThat(r.getLockedBy()).isEqualTo("Trưởng nhóm A");
            assertThat(r.isCanClaim()).isFalse();
            assertThat(r.isCanComplete()).isFalse();
            stubStrings("SELECT u.full_name FROM theses t", List.of());
            assertThat(service.getTask("task-1").getLockedBy()).isEqualTo("trưởng nhóm");
        }

        @Test
        @DisplayName("Thành viên nhóm giữ task của bạn cùng nhóm thì claim và complete được")
        void groupMemberHolding() {
            full("student-2");
            when(runtimeService.getVariable(PROCESS, "studentIds")).thenReturn("student-1,student-2");
            TaskResponse r = service.getTask("task-1");
            assertThat(r.isCanClaim()).isTrue();
            assertThat(r.isCanComplete()).isTrue();
        }

        @Test
        @DisplayName("Task không tồn tại / chưa đăng nhập")
        void errors() {
            when(taskQuery.singleResult()).thenReturn(null);
            assertThrows(ResourceNotFoundException.class, () -> service.getTask("x"));
            full("student-1");
            when(currentUserService.getCurrentUser()).thenReturn(Optional.empty());
            assertThrows(AccessDeniedException.class, () -> service.getTask("task-1"));
        }

        @Test
        @DisplayName("REVIEW cần TASKS_APPROVE mới complete được")
        void reviewNeedsApprove() {
            full("student-1");
            stubStrings("SELECT ws.kind", List.of("REVIEW"));
            when(permissionGuard.allowed(eq("TASKS_APPROVE"), any())).thenReturn(false);
            assertThat(service.getTask("task-1").isCanComplete()).isFalse();
        }
    }

    // ---------------------------------------------------------------- claimTask

    @Nested
    @DisplayName("claimTask")
    class Claim {
        @Test
        @DisplayName("Chỉ được nhận việc cho bản thân, bị khóa thì từ chối")
        void denied() {
            Task t = task("task-1", "x", null);
            when(taskQuery.singleResult()).thenReturn(t);
            assertThrows(AccessDeniedException.class, () -> service.claimTask("task-1", "other"));
            when(currentUserService.getCurrentUser()).thenReturn(Optional.empty());
            assertThrows(AccessDeniedException.class, () -> service.claimTask("task-1", "student-1"));
            when(currentUserService.getCurrentUser()).thenReturn(Optional.of(student));
            stubObject("m.locked=true", Integer.class, 1);
            IdentityLink studentLink = userLink("student-1");
            when(taskService.getIdentityLinksForTask("task-1")).thenReturn(List.of(studentLink));
            assertThat(assertThrows(AccessDeniedException.class, () -> service.claimTask("task-1", "student-1")).getMessage()).contains("khóa");
            stubObject("m.locked=true", Integer.class, null);
            stubObject("m.locked=true", Integer.class, 0);
            when(taskService.getIdentityLinksForTask("task-1")).thenReturn(List.of());
            assertThrows(AccessDeniedException.class, () -> service.claimTask("task-1", "student-1"));
        }

        @Test
        @DisplayName("Nhận task chưa ai giữ")
        void claims() {
            Task t = task("task-1", "x", null);
            when(taskQuery.singleResult()).thenReturn(t);
            IdentityLink studentLink = userLink("student-1");
            when(taskService.getIdentityLinksForTask("task-1")).thenReturn(List.of(studentLink));
            service.claimTask("task-1", "student-1");
            verify(taskService).claim("task-1", "student-1");
        }

        @Test
        @DisplayName("Thành viên nhóm tiếp quản task do bạn cùng nhóm đang giữ")
        void takeover() {
            Task t = task("task-1", "x", "student-2");
            when(taskQuery.singleResult()).thenReturn(t);
            when(runtimeService.getVariable(PROCESS, "studentIds")).thenReturn("student-1,student-2");
            service.claimTask("task-1", "student-1");
            verify(taskService).setAssignee("task-1", "student-1");
            verify(taskService, never()).claim(anyString(), anyString());
        }

        @Test
        @DisplayName("Người dùng không tồn tại")
        void unknownUser() {
            Task t = task("task-1", "x", "student-1");
            when(taskQuery.singleResult()).thenReturn(t);
            when(userRepository.findById("student-1")).thenReturn(Optional.empty());
            assertThrows(ResourceNotFoundException.class, () -> service.claimTask("task-1", "student-1"));
        }
    }

    // ---------------------------------------------------------------- findTasks

    @Nested
    @DisplayName("findTasks")
    class FindTasks {
        private Task mine;

        @BeforeEach
        void init() {
            mine = task("task-1", "reviewProposal", "student-1");
            when(taskQuery.list()).thenReturn(List.of(mine));
        }

        @Test
        @DisplayName("Chưa đăng nhập")
        void anonymous() {
            when(currentUserService.getCurrentUser()).thenReturn(Optional.empty());
            assertThrows(AccessDeniedException.class, () -> service.findTasks(null, null));
        }

        @Test
        @DisplayName("Không được xem tác vụ người khác hoặc nhóm không thuộc")
        void denied() {
            assertThrows(AccessDeniedException.class, () -> service.findTasks("someone", null));
            stubStrings("SELECT DISTINCT r.role_code", List.of("LECTURER"));
            assertThrows(AccessDeniedException.class, () -> service.findTasks(null, "FACULTY_STAFF"));
        }

        @Test
        @DisplayName("Không lọc: gom task nhận, của nhóm, candidate group; loại trùng theo id")
        void noFilter() {
            stubStrings("SELECT t.process_instance_id", List.of(PROCESS));
            stubStrings("SELECT DISTINCT r.role_code", List.of("STUDENT"));
            assertThat(service.findTasks(null, null)).hasSize(1);
            // Giảng viên không có nhóm task, và student không có process nhóm
            stubStrings("SELECT t.process_instance_id", List.of());
            assertThat(service.findTasks(null, null)).hasSize(1);
            when(currentUserService.getCurrentUser()).thenReturn(Optional.of(lecturer));
            when(taskQuery.list()).thenReturn(List.of());
            assertThat(service.findTasks(null, null)).isEmpty();
        }

        @Test
        @DisplayName("Lọc theo nhóm với người không phải admin")
        void groupFilter() {
            stubStrings("SELECT DISTINCT r.role_code", List.of("STUDENT"));
            Task unassigned = task("task-2", "x", null);
            Task held = task("task-3", "y", "student-1");
            when(taskQuery.list()).thenReturn(List.of(unassigned, held, mine));
            IdentityLink studentLink = userLink("student-1");
            IdentityLink studentGroup = groupLink("STUDENT");
            IdentityLink otherGroup = groupLink("OTHER");
            when(taskService.getIdentityLinksForTask("task-2")).thenReturn(List.of(studentLink));
            when(taskService.getIdentityLinksForTask("task-3")).thenReturn(List.of(studentGroup));
            when(taskService.getIdentityLinksForTask("task-1")).thenReturn(List.of(otherGroup));
            stubObject("FROM user_roles ur", Integer.class, 1);
            assertThat(service.findTasks(null, "STUDENT")).hasSize(2);
        }

        @Test
        @DisplayName("Lọc theo assignee của chính mình và admin với mọi bộ lọc")
        void assigneeAndAdmin() {
            assertThat(service.findTasks("student-1", null)).hasSize(1);
            verify(taskQuery).taskAssignee("student-1");
            when(currentUserService.getCurrentUser()).thenReturn(Optional.of(user("admin", "ADMIN")));
            assertThat(service.findTasks("student-1", "STUDENT")).hasSize(1);
            assertThat(service.findTasks(null, null)).hasSize(1);
            verify(taskQuery).taskCandidateGroup("STUDENT");
        }
    }

    // ---------------------------------------------------------------- completeTask: nộp hồ sơ

    @Nested
    @DisplayName("completeTask - bước SUBMIT chi tiết")
    class SubmitDetails {
        private Map<String, Object> vars(Object... kv) {
            return new HashMap<>(row(kv));
        }

        private String fail(Map<String, Object> v) {
            return assertThrows(IllegalArgumentException.class, () -> service.completeTask("task-1", v)).getMessage();
        }

        @BeforeEach
        void init() {
            givenNextTask("reviewProposal", "lect-1");
        }

        @Test
        @DisplayName("Task do bạn cùng nhóm giữ thì tiếp quản; không phải nhóm thì từ chối")
        void takeover() {
            givenTask("reviseProposal", "SUBMIT", "student-2", student);
            when(runtimeService.getVariable(PROCESS, "studentIds")).thenReturn("student-1,student-2");
            when(taskService.getIdentityLinksForTask("task-1")).thenReturn(List.of());
            service.completeTask("task-1", vars("content", "nd", "explanation", "giải trình"));
            verify(taskService).setAssignee("task-1", "student-1");
        }

        @Test
        @DisplayName("Revise: bắt buộc giải trình; đổi tên đề tài hợp lệ / không hợp lệ")
        void reviseTitles() {
            givenTask("reviseProposal", "SUBMIT", "student-1", student);
            assertThat(fail(vars("content", "nd"))).contains("giải trình");
            assertThat(fail(vars("content", "nd", "explanation", " "))).contains("giải trình");
            assertThat(fail(vars("content", "nd", "explanation", "ok", "title", " "))).contains("Tên đề tài không hợp lệ");
            assertThat(fail(vars("content", "nd", "explanation", "ok", "title", "t".repeat(256)))).contains("Tên đề tài không hợp lệ");
            assertThat(fail(vars("content", "nd", "explanation", "ok", "titleEn", " "))).contains("tiếng Anh");
            assertThat(fail(vars("content", "nd", "explanation", "ok", "titleEn", "e".repeat(256)))).contains("tối đa 255");
            service.completeTask("task-1", vars("content", "nd", "explanation", "ok", "title", " Tên mới ", "titleEn", " New "));
            assertThat(thesis.getTitle()).isEqualTo("Tên mới");
            assertThat(thesis.getTitleEn()).isEqualTo("New");
            ArgumentCaptor<Map<String, Object>> sent = varsCaptor;
            verify(taskService).complete(eq("task-1"), sent.capture());
            assertThat(sent.getValue()).doesNotContainKeys("title", "titleEn", "explanation", "previousTitle");
        }

        @Test
        @DisplayName("Đề tài cũ chưa có tên tiếng Anh phải bổ sung khi nộp lại")
        void missingTitleEn() {
            thesis.setTitleEn(null);
            givenTask("reviseProposal", "SUBMIT", "student-1", student);
            assertThat(fail(vars("content", "nd", "explanation", "ok"))).contains("tiếng Anh");
        }

        @Test
        @DisplayName("submitProposal sau phản hồi 'yêu cầu sửa' cần giải trình")
        void submitAfterFeedback() {
            givenTask("submitProposal", "SUBMIT", "student-1", student);
            stubObject("FROM thesis_feedback", Boolean.class, true);
            assertThat(fail(vars("content", "nd"))).contains("giải trình");
            stubObject("FROM thesis_feedback", Boolean.class, false);
            service.completeTask("task-1", vars("content", "nd", "title", "Hệ thống quản lý đồ án"));
            verify(taskService).complete(eq("task-1"), anyMap());
        }

        @Test
        @DisplayName("Bước nộp có cấu hình: yêu cầu file, chữ ký, biểu mẫu")
        void customStepSettings() {
            givenTask("finalReport", "SUBMIT", "student-1", student);
            givenSettings("{\"requireUpload\":true,\"signatureMode\":\"DRAW\",\"fields\":[{\"tag\":\"abc\",\"required\":true,\"label\":\"ABC\"}]}");
            String pdf = "/api/theses/thesis-1/attachments/a.pdf";
            assertThat(fail(vars("content", "nd"))).contains("PDF");
            assertThat(fail(vars("content", "nd", "attachmentUrl", pdf, "formData", map("abc", "v")))).contains("ký xác nhận");
            assertThat(fail(vars("content", "nd", "attachmentUrl", pdf, "signature", "abc", "formData", map("abc", "v")))).contains("ký xác nhận");
            assertThat(fail(vars("content", "nd", "attachmentUrl", pdf, "signature", PNG))).contains("Cần nhập: ABC");
            service.completeTask("task-1", vars("content", "nd", "attachmentUrl", pdf, "signature", PNG, "formData", map("abc", "v")));
            verify(jdbc).update(contains("INSERT INTO thesis_submissions"), any(Object[].class));
        }

        @Test
        @DisplayName("Bước nộp cho phép bỏ upload qua cấu hình requireUpload=false")
        void optionalUpload() {
            givenTask("finalReport", "SUBMIT", "student-1", student);
            givenSettings("{\"requireUpload\":false}");
            service.completeTask("task-1", vars("content", "nd"));
            verify(taskService).complete(eq("task-1"), anyMap());
        }

        @Test
        @DisplayName("Bước ký đề cương: nội dung/tên phải trùng bản đã duyệt, mọi người ký đủ mới gửi được")
        void signedProposal() {
            givenTask("submitSignedProposal", "SUBMIT", "student-1", student);
            when(runtimeService.getVariable(PROCESS, "studentIds")).thenReturn("student-1,student-2");
            stubStrings("ORDER BY user_id", List.of("student-1", "student-2"));
            lenient().when(jdbc.queryForObject(contains("explanation IS NOT NULL"), eq(Boolean.class), any(Object[].class))).thenReturn(true);
            stubObject("SELECT full_name FROM users", String.class, "Tên SV");
            assertThat(fail(vars("content", "nd"))).contains("không được thay đổi nội dung");
            stubStrings("SELECT content FROM thesis_submissions", List.of("nd"));
            assertThat(fail(vars("content", "khác"))).contains("không được thay đổi nội dung");
            assertThat(fail(vars("content", "nd", "title", "Tên khác"))).contains("không được đổi tên");
            assertThat(fail(vars("content", "nd", "titleEn", "Other"))).contains("không được đổi tên");
            stubStrings("SELECT signature FROM thesis_proposal_signatures", List.of());
            assertThat(fail(vars("content", "nd", "signature", PNG))).contains("chưa ký xác nhận");
            stubStrings("SELECT signature FROM thesis_proposal_signatures", List.of(PNG));
            service.completeTask("task-1", vars("content", "nd", "signature", PNG, "title", thesis.getTitle(), "titleEn", thesis.getTitleEn()));
            verify(jdbc, org.mockito.Mockito.atLeastOnce()).update(contains("INSERT INTO thesis_proposal_signatures"), any(Object[].class));
            verify(taskService).complete(eq("task-1"), anyMap());
        }

        @Test
        @DisplayName("Bước SUBMIT không phải đề cương kiểm tra thời hạn bước")
        void windowForNonProposal() {
            givenTask("finalReport", "SUBMIT", "student-1", student);
            givenSettings("{\"requireUpload\":false}");
            stubMaps("round_step_windows", List.of(row("opens_at", OffsetDateTime.now().plusDays(1), "closes_at", OffsetDateTime.now().plusDays(2))));
            assertThat(fail(vars("content", "nd"))).contains("chưa mở");
        }
    }

    // ---------------------------------------------------------------- completeTask: duyệt

    @Nested
    @DisplayName("completeTask - bước REVIEW chi tiết")
    class ReviewDetails {
        @BeforeEach
        void init() {
            givenNextTask("registerThesis", "student-1");
        }

        private String fail(Map<String, Object> v) {
            return assertThrows(IllegalArgumentException.class, () -> service.completeTask("task-1", v)).getMessage();
        }

        @Test
        @DisplayName("advisorSignature được duyệt kèm chữ ký thì xóa chữ ký SV cũ")
        void advisorApproves() {
            givenTask("advisorSignature", "REVIEW", "lect-1", lecturer);
            service.completeTask("task-1", map("approved", true, "comment", "ok", "signature", PNG));
            verify(jdbc).update(contains("DELETE FROM thesis_proposal_signatures"), any(Object[].class));
            verify(jdbc).update(contains("INSERT INTO thesis_feedback"), any(Object[].class));
        }

        @Test
        @DisplayName("Chữ ký quá lớn bị từ chối")
        void signatureTooLarge() {
            givenTask("advisorSignature", "REVIEW", "lect-1", lecturer);
            assertThat(fail(map("approved", false, "comment", "sửa", "signature", PNG + "x".repeat(400_000)))).contains("quá lớn");
        }

        @Test
        @DisplayName("Cấu hình bước có signatureMode: duyệt cần chữ ký, từ chối thì không")
        void configuredSignature() {
            givenTask("customReview", "REVIEW", "staff-1", staff);
            givenSettings("{\"signatureMode\":\"DRAW\"}");
            assertThat(fail(map("approved", true, "comment", "ok"))).contains("chữ ký");
            service.completeTask("task-1", map("approved", false, "comment", "sửa lại"));
            verify(taskService).complete(eq("task-1"), anyMap());
        }

        @Test
        @DisplayName("Chế độ FEEDBACK luôn đi tiếp")
        void feedbackMode() {
            givenTask("customReview", "REVIEW", "staff-1", staff);
            stubStrings("reviewMode", List.of("FEEDBACK"));
            service.completeTask("task-1", map("approved", false, "comment", "x"));
            ArgumentCaptor<Map<String, Object>> sent = varsCaptor;
            verify(taskService).complete(eq("task-1"), sent.capture());
            assertThat(sent.getValue()).containsEntry("approved", true);
        }
    }

    // ---------------------------------------------------------------- thông báo bước kế tiếp

    @Nested
    @DisplayName("Thông báo bước kế tiếp (enqueueNextTask)")
    class NextTaskNotification {
        @BeforeEach
        void init() {
            givenTask("facultyFinalApproval", "REVIEW", "staff-1", staff);
        }

        private List<Notice> run() {
            service.completeTask("task-1", map("approved", true, "comment", "ok"));
            ArgumentCaptor<Notice> c = ArgumentCaptor.forClass(Notice.class);
            verify(notifications, org.mockito.Mockito.atLeastOnce()).publish(c.capture());
            return c.getAllValues();
        }

        @Test
        @DisplayName("Không còn task active thì không có thông báo TASK_NEXT")
        void noActive() {
            when(taskQuery.list()).thenReturn(List.of());
            assertThat(run()).extracting(Notice::templateCode).doesNotContain("TASK_NEXT");
            assertThat(thesis.getCurrentStatus()).isEqualTo("COMPLETED");
        }

        @Test
        @DisplayName("Người nhận từ identity link, kèm hạn chót")
        void identityLinks() {
            Task next = givenNextTask("x", null);
            when(next.getDueDate()).thenReturn(new Date());
            IdentityLink u1a = userLink("u1");
            IdentityLink u1b = userLink("u1");
            IdentityLink g = groupLink("G");
            when(taskService.getIdentityLinksForTask("task-next")).thenReturn(List.of(u1a, u1b, g));
            Notice notice = run().get(1);
            assertThat(notice.userIds()).containsExactly("u1");
            assertThat(notice.vars().get("hanChot")).isNotEqualTo("Theo lịch của đợt");
        }

        @Test
        @DisplayName("Theo vai trò STUDENT / LECTURER / nhóm khác")
        void byRole() {
            givenNextTask("x", null);
            stubStrings("SELECT assignee_role", List.of("STUDENT"));
            stubStrings("SELECT DISTINCT user_id FROM members", List.of("student-1", "student-2"));
            Notice n = run().get(1);
            assertThat(n.userIds()).containsExactly("student-1", "student-2");
            assertThat(n.link()).isEqualTo("/student/progress");

            org.mockito.Mockito.clearInvocations(notifications);
            stubStrings("SELECT assignee_role", List.of("LECTURER"));
            stubStrings("SELECT lecturer_id FROM theses WHERE id", List.of("lect-1"));
            assertThat(run().get(1).userIds()).containsExactly("lect-1");

            org.mockito.Mockito.clearInvocations(notifications);
            stubStrings("SELECT assignee_role", List.of("FACULTY_STAFF"));
            stubStrings("SELECT DISTINCT ur.user_id", List.of("staff-1"));
            Notice last = run().get(1);
            assertThat(last.userIds()).containsExactly("staff-1");
            assertThat(last.link()).isEqualTo("/tasks");
        }

        @Test
        @DisplayName("Không có người nhận thì không gửi TASK_NEXT")
        void noRecipients() {
            givenNextTask("x", null);
            assertThat(run()).extracting(Notice::templateCode).containsExactly("CASE_RESULT");
        }

        @Test
        @DisplayName("Phản hồi bị yêu cầu sửa không kèm nhận xét ghi 'Không có'; hồ sơ không có tên")
        void feedbackDefaults() {
            thesis.setTitle(null);
            service.completeTask("task-1", map("approved", false, "comment", "cần sửa"));
            ArgumentCaptor<Notice> c = ArgumentCaptor.forClass(Notice.class);
            verify(notifications).publish(c.capture());
            assertThat(c.getValue().vars()).containsEntry("ketQua", "cần chỉnh sửa").containsEntry("tenHoSo", "");
        }
    }
}
