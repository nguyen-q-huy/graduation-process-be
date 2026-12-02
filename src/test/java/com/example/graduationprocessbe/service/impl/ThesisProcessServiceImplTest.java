package com.example.graduationprocessbe.service.impl;

import com.example.graduationprocessbe.dto.request.CreateThesisRequest;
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
import org.mockito.Captor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import tools.jackson.databind.json.JsonMapper;

import java.time.OffsetDateTime;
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
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("ThesisProcessServiceImpl")
class ThesisProcessServiceImplTest {

    private static final String ROUND = "round-1";
    private static final String PROCESS = "proc-1";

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

    @Captor private ArgumentCaptor<Notice> noticeCaptor;
    @Captor private ArgumentCaptor<Map<String, Object>> varsCaptor;
    @Captor private ArgumentCaptor<Object> payloadCaptor;

    private TaskQuery taskQuery;
    private User student;
    private User lecturer;
    private User staff;
    private Thesis thesis;

    @BeforeEach
    void setUp() {
        student = user("student-1", "STUDENT");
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
        stubObject("SELECT phase_id FROM theses", String.class, ROUND);
        stubObject("SELECT name FROM thesis_rounds", String.class, "Đợt 1");
        stubStrings("UNION SELECT lecturer_id", List.of("student-1", "lect-1"));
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

    private static Map<String, Object> row(Object... keyValues) {
        Map<String, Object> map = new HashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) map.put((String) keyValues[i], keyValues[i + 1]);
        return map;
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

    /** Task đang chờ ở bước {@code key} với loại bước {@code kind}, đã được {@code assignee} nhận. */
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

    private void givenWindow(OffsetDateTime opens, OffsetDateTime closes) {
        stubMaps("round_step_windows", List.of(row("opens_at", opens, "closes_at", closes)));
    }

    private Map<String, Object> review(Boolean approved, String comment) {
        Map<String, Object> vars = new HashMap<>();
        if (approved != null) vars.put("approved", approved);
        if (comment != null) vars.put("comment", comment);
        return vars;
    }

    // ---------------------------------------------------------------- nộp đề tài

    @Nested
    @DisplayName("Nộp (đăng ký) đề tài")
    class SubmitThesis {

        private CreateThesisRequest request;

        @BeforeEach
        void setUp() {
            request = new CreateThesisRequest();
            request.setTitle("Hệ thống quản lý đồ án");
            request.setTitleEn("Thesis management system");
            request.setStudentId("student-1");
            request.setLecturerId("lect-1");
            request.setPhaseId(ROUND);
            when(currentUserService.getCurrentUser()).thenReturn(Optional.of(student));
            when(userRepository.findById("student-1")).thenReturn(Optional.of(student));
            when(userRepository.findById("lect-1")).thenReturn(Optional.of(lecturer));
            stubMaps("FROM thesis_rounds WHERE id=? AND active=true", List.of(row(
                    "registration_opens_at", OffsetDateTime.now().minusDays(1),
                    "registration_closes_at", OffsetDateTime.now().plusDays(1))));
            stubObject("FROM round_lecturers", Integer.class, 1);
            stubObject("FROM theses WHERE phase_id", Integer.class, 0);
            stubObject("FROM members WHERE thesis_round_id", Integer.class, 0);
            stubMaps("SELECT workflow_definition_id", List.of(row("workflow_definition_id", "def-1")));
            stubStrings("ORDER BY user_id", List.of("student-1"));
        }

        private void givenProcessStartsWith(String firstStep) {
            ProcessInstance instance = mock(ProcessInstance.class);
            when(instance.getId()).thenReturn(PROCESS);
            when(runtimeService.startProcessInstanceById(anyString(), anyString(), anyMap())).thenReturn(instance);
            Task first = task("task-first", firstStep, null);
            when(taskQuery.singleResult()).thenReturn(first);
        }

        @Test
        @DisplayName("Thành công: khởi chạy process, hoàn thành bước nộp và ghi audit SUBMIT_PROPOSAL")
        void startsProcessAndWritesAudit() {
            // Given
            givenProcessStartsWith("submitProposal");
            givenNextTask("reviewProposal", null);
            stubStrings("SELECT assignee_role", List.of("FACULTY_STAFF"));
            stubStrings("SELECT DISTINCT ur.user_id", List.of("staff-1"));

            // When
            service.createThesis(request);

            // Then
            verify(runtimeService).startProcessInstanceById(eq("def-1"), eq("thesis-1"), varsCaptor.capture());
            assertThat(varsCaptor.getValue())
                    .containsEntry("thesisId", "thesis-1")
                    .containsEntry("studentId", "student-1")
                    .containsEntry("lecturerId", "lect-1");
            verify(taskService).complete(eq("task-first"), anyMap());
            ArgumentCaptor<Thesis> saved = ArgumentCaptor.forClass(Thesis.class);
            verify(thesisRepository, atLeastOnce()).saveAndFlush(saved.capture());
            Thesis created = saved.getValue();
            assertThat(created.getProcessInstanceId()).isEqualTo(PROCESS);
            assertThat(created.getCurrentStatus()).isEqualTo("reviewProposal");
            verify(auditLogService).record(eq(PROCESS), eq(student), eq("SUBMIT_PROPOSAL"), eq("submitProposal"), any());
        }

        @Test
        @DisplayName("Thành công: thông báo bước tiếp theo cho người xử lý")
        void notifiesNextStepOwner() {
            givenProcessStartsWith("submitProposal");
            givenNextTask("reviewProposal", null);
            stubStrings("SELECT assignee_role", List.of("FACULTY_STAFF"));
            stubStrings("SELECT DISTINCT ur.user_id", List.of("staff-1"));

            service.createThesis(request);

            verify(notifications).publish(noticeCaptor.capture());
            assertThat(noticeCaptor.getValue().templateCode()).isEqualTo("TASK_NEXT");
            assertThat(noticeCaptor.getValue().userIds()).containsExactly("staff-1");
        }

        @Test
        @DisplayName("Sinh viên chỉ được đăng ký đề tài của chính mình")
        void rejectsRegistrationForAnotherStudent() {
            request.setStudentId("other-student");

            assertThrows(AccessDeniedException.class, () -> service.createThesis(request));

            verify(runtimeService, never()).startProcessInstanceById(anyString(), anyString(), anyMap());
        }

        @Test
        @DisplayName("Giảng viên đăng ký thay sinh viên bị từ chối")
        void rejectsNonStudentActor() {
            when(currentUserService.getCurrentUser()).thenReturn(Optional.of(lecturer));

            assertThrows(AccessDeniedException.class, () -> service.createThesis(request));

            verify(thesisRepository, never()).saveAndFlush(any());
        }

        @Test
        @DisplayName("GVHD phải có vai trò giảng viên")
        void rejectsSupervisorWhoIsNotLecturer() {
            when(userRepository.findById("lect-1")).thenReturn(Optional.of(user("lect-1", "STUDENT")));

            assertThrows(IllegalArgumentException.class, () -> service.createThesis(request));

            verify(thesisRepository, never()).saveAndFlush(any());
        }

        @Test
        @DisplayName("Ngoài thời gian đăng ký thì ném exception")
        void rejectsOutsideRegistrationWindow() {
            stubMaps("FROM thesis_rounds WHERE id=? AND active=true", List.of(row(
                    "registration_opens_at", OffsetDateTime.now().minusDays(5),
                    "registration_closes_at", OffsetDateTime.now().minusDays(1))));

            IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> service.createThesis(request));

            assertThat(ex.getMessage()).contains("Ngoài thời gian đăng ký");
            verify(runtimeService, never()).startProcessInstanceById(anyString(), anyString(), anyMap());
        }

        @Test
        @DisplayName("Đợt không hoạt động thì ném exception")
        void rejectsInactiveRound() {
            stubMaps("FROM thesis_rounds WHERE id=? AND active=true", List.of());

            assertThrows(IllegalArgumentException.class, () -> service.createThesis(request));
        }

        @Test
        @DisplayName("Giảng viên chưa tham gia đợt thì ném exception")
        void rejectsLecturerNotInRound() {
            stubObject("FROM round_lecturers", Integer.class, 0);

            assertThrows(IllegalArgumentException.class, () -> service.createThesis(request));
        }

        @Test
        @DisplayName("Sinh viên đã đăng ký trong đợt thì ném exception")
        void rejectsDuplicateRegistration() {
            stubObject("FROM theses WHERE phase_id", Integer.class, 1);

            assertThrows(IllegalArgumentException.class, () -> service.createThesis(request));
        }

        @Test
        @DisplayName("Quy trình không bắt đầu bằng bước nộp đề cương thì ném exception")
        void rejectsProcessNotStartingWithSubmitProposal() {
            givenProcessStartsWith("reviewProposal");

            assertThrows(IllegalArgumentException.class, () -> service.createThesis(request));

            verify(taskService, never()).complete(anyString(), anyMap());
            verify(auditLogService, never()).record(any(), any(), any(), any(), any());
        }

        @Test
        @DisplayName("Đợt chưa gán quy trình thì ném exception")
        void rejectsRoundWithoutWorkflow() {
            stubMaps("SELECT workflow_definition_id", List.of());

            assertThrows(IllegalArgumentException.class, () -> service.createThesis(request));

            verify(runtimeService, never()).startProcessInstanceById(anyString(), anyString(), anyMap());
        }
    }

    // ---------------------------------------------------------------- duyệt / từ chối

    @Nested
    @DisplayName("Duyệt task (REVIEW)")
    class ReviewTask {

        @BeforeEach
        void setUp() {
            givenTask("facultyFinalApproval", "REVIEW", "staff-1", staff);
        }

        @Test
        @DisplayName("Duyệt: complete task với đúng variables, cập nhật trạng thái và ghi audit COMPLETE_TASK")
        void approveCompletesTaskAndAudits() {
            // Given
            givenNextTask("registerThesis", "student-1");

            // When
            service.completeTask("task-1", review(true, "Đạt yêu cầu"));

            // Then
            verify(taskService).complete(eq("task-1"), varsCaptor.capture());
            assertThat(varsCaptor.getValue())
                    .containsEntry("approved", true)
                    .containsEntry("comment", "Đạt yêu cầu");
            assertThat(thesis.getCurrentStatus()).isEqualTo("registerThesis");
            verify(thesisRepository).save(thesis);
            verify(auditLogService).record(eq(PROCESS), eq(staff), eq("COMPLETE_TASK"),
                    eq("facultyFinalApproval"), payloadCaptor.capture());
            assertThat(payloadCaptor.getValue()).isInstanceOf(Map.class);
            verify(jdbc).update(contains("INSERT INTO thesis_feedback"), any(Object[].class));
        }

        @Test
        @DisplayName("Duyệt: gửi phản hồi kết quả cho sinh viên và thông báo bước tiếp theo")
        void approveNotifiesStudentAndNextOwner() {
            givenNextTask("registerThesis", "student-1");
            stubStrings("SELECT assignee_role", List.of("STUDENT"));

            service.completeTask("task-1", review(true, "Đạt yêu cầu"));

            verify(notifications, times(2)).publish(noticeCaptor.capture());
            List<Notice> notices = noticeCaptor.getAllValues();
            assertThat(notices).extracting(Notice::templateCode).containsExactly("CASE_RESULT", "TASK_NEXT");
            assertThat(notices.get(0).vars()).containsEntry("ketQua", "đã được duyệt");
            assertThat(notices.get(0).userIds()).containsExactlyInAnyOrder("student-1", "lect-1");
            assertThat(notices.get(1).userIds()).containsExactly("student-1");
            assertThat(notices.get(1).link()).isEqualTo("/student/progress");
        }

        @Test
        @DisplayName("Duyệt bước cuối: process kết thúc thì trạng thái là COMPLETED và không có thông báo bước kế")
        void approveLastStepCompletesThesis() {
            when(taskQuery.list()).thenReturn(List.of());

            service.completeTask("task-1", review(true, null));

            assertThat(thesis.getCurrentStatus()).isEqualTo("COMPLETED");
            verify(notifications, times(1)).publish(noticeCaptor.capture());
            assertThat(noticeCaptor.getValue().templateCode()).isEqualTo("CASE_RESULT");
        }

        @Test
        @DisplayName("Từ chối: gửi phản hồi 'cần chỉnh sửa' kèm nhận xét cho sinh viên")
        void rejectSendsFeedbackToStudent() {
            givenNextTask("reviseProposal", "student-1");

            service.completeTask("task-1", review(false, "Cần bổ sung phần phương pháp"));

            verify(taskService).complete(eq("task-1"), varsCaptor.capture());
            assertThat(varsCaptor.getValue()).containsEntry("approved", false);
            verify(notifications, times(2)).publish(noticeCaptor.capture());
            Notice feedback = noticeCaptor.getAllValues().get(0);
            assertThat(feedback.templateCode()).isEqualTo("CASE_RESULT");
            assertThat(feedback.vars())
                    .containsEntry("ketQua", "cần chỉnh sửa")
                    .containsEntry("nhanXet", "Cần bổ sung phần phương pháp");
            assertThat(feedback.userIds()).contains("student-1");
            assertThat(feedback.link()).isEqualTo("/student/progress");
            verify(auditLogService).record(eq(PROCESS), eq(staff), eq("COMPLETE_TASK"), eq("facultyFinalApproval"), any());
        }

        @Test
        @DisplayName("Từ chối mà không ghi nhận xét thì ném exception")
        void rejectWithoutCommentFails() {
            assertThrows(IllegalArgumentException.class, () -> service.completeTask("task-1", review(false, "  ")));

            verify(taskService, never()).complete(anyString(), anyMap());
            verify(auditLogService, never()).record(any(), any(), any(), any(), any());
        }

        @Test
        @DisplayName("Không chọn duyệt/yêu cầu sửa thì ném exception")
        void missingDecisionFails() {
            assertThrows(IllegalArgumentException.class, () -> service.completeTask("task-1", review(null, "ok")));

            verify(taskService, never()).complete(anyString(), anyMap());
        }

        @Test
        @DisplayName("Bước chế độ FEEDBACK luôn đi nhánh tiếp tục dù người duyệt chọn sửa")
        void feedbackModeAlwaysContinues() {
            stubStrings("config->>'reviewMode'", List.of("FEEDBACK"));

            service.completeTask("task-1", review(false, "Góp ý thêm"));

            verify(taskService).complete(eq("task-1"), varsCaptor.capture());
            assertThat(varsCaptor.getValue()).containsEntry("approved", true);
        }

        @Test
        @DisplayName("Chữ ký bị che trong audit và không đưa vào biến process")
        void signatureIsMaskedInAudit() {
            givenTask("advisorSignature", "REVIEW", "staff-1", staff);
            Map<String, Object> vars = review(true, "Đồng ý");
            vars.put("signature", "data:image/png;base64,AAAA");

            service.completeTask("task-1", vars);

            verify(auditLogService).record(eq(PROCESS), eq(staff), eq("COMPLETE_TASK"), eq("advisorSignature"), payloadCaptor.capture());
            @SuppressWarnings("unchecked")
            Map<String, Object> audited = (Map<String, Object>) payloadCaptor.getValue();
            assertThat(audited).containsEntry("signature", "[chữ ký]");
            verify(taskService).complete(eq("task-1"), varsCaptor.capture());
            assertThat(varsCaptor.getValue()).doesNotContainKey("signature");
        }

        @Test
        @DisplayName("Duyệt bước giảng viên ký mà thiếu chữ ký thì ném exception")
        void advisorApprovalNeedsSignature() {
            givenTask("advisorSignature", "REVIEW", "staff-1", staff);

            assertThrows(IllegalArgumentException.class, () -> service.completeTask("task-1", review(true, "ok")));

            verify(taskService, never()).complete(anyString(), anyMap());
        }

        @Test
        @DisplayName("Chỉ các biến được phép mới được chuyển vào process")
        void unknownVariablesAreDropped() {
            Map<String, Object> vars = review(true, "ok");
            vars.put("isAdmin", true);

            service.completeTask("task-1", vars);

            verify(taskService).complete(eq("task-1"), varsCaptor.capture());
            assertThat(varsCaptor.getValue()).doesNotContainKey("isAdmin");
        }
    }

    // ---------------------------------------------------------------- hạn nộp

    @Nested
    @DisplayName("Kiểm tra thời hạn bước (checkStepWindow)")
    class StepWindow {

        @BeforeEach
        void setUp() {
            givenTask("facultyFinalApproval", "REVIEW", "staff-1", staff);
        }

        @Test
        @DisplayName("Quá hạn đóng thì ném exception và không complete task")
        void afterCloseFails() {
            givenWindow(OffsetDateTime.now().minusDays(10), OffsetDateTime.now().minusDays(1));

            IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                    () -> service.completeTask("task-1", review(true, "ok")));

            assertThat(ex.getMessage()).contains("hết hạn");
            verify(taskService, never()).complete(anyString(), anyMap());
            verify(auditLogService, never()).record(any(), any(), any(), any(), any());
            verify(notifications, never()).publish(any());
        }

        @Test
        @DisplayName("Chưa tới giờ mở thì ném exception")
        void beforeOpenFails() {
            givenWindow(OffsetDateTime.now().plusDays(1), OffsetDateTime.now().plusDays(5));

            IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                    () -> service.completeTask("task-1", review(true, "ok")));

            assertThat(ex.getMessage()).contains("chưa mở");
            verify(taskService, never()).complete(anyString(), anyMap());
        }

        @Test
        @DisplayName("Trong khoảng mở thì hoàn thành bình thường")
        void insideWindowSucceeds() {
            givenWindow(OffsetDateTime.now().minusDays(1), OffsetDateTime.now().plusDays(1));

            service.completeTask("task-1", review(true, "ok"));

            verify(taskService).complete(eq("task-1"), anyMap());
        }

        @Test
        @DisplayName("Không cấu hình cửa sổ thì không giới hạn")
        void noWindowMeansNoLimit() {
            service.completeTask("task-1", review(true, "ok"));

            verify(taskService).complete(eq("task-1"), anyMap());
        }

        @Test
        @DisplayName("Nộp báo cáo (SUBMIT) ngoài hạn thì ném exception")
        void submitStepAfterCloseFails() {
            givenTask("finalReport", "SUBMIT", "student-1", student);
            givenWindow(OffsetDateTime.now().minusDays(10), OffsetDateTime.now().minusHours(1));
            Map<String, Object> vars = new HashMap<>();
            vars.put("content", "Báo cáo");
            vars.put("attachmentUrl", "/api/theses/thesis-1/attachments/a.pdf");

            IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                    () -> service.completeTask("task-1", vars));

            assertThat(ex.getMessage()).contains("hết hạn");
            verify(taskService, never()).complete(anyString(), anyMap());
        }
    }

    // ---------------------------------------------------------------- phân quyền

    @Nested
    @DisplayName("Phân quyền task (authorizeTask / canAccessTask)")
    class TaskAuthorization {

        @Test
        @DisplayName("Task đã giao cho người khác thì ném AccessDenied")
        void taskAssignedToSomeoneElse() {
            givenTask("facultyFinalApproval", "REVIEW", "other-staff", staff);

            assertThrows(AccessDeniedException.class, () -> service.completeTask("task-1", review(true, "ok")));

            verify(taskService, never()).complete(anyString(), anyMap());
            verify(auditLogService, never()).record(any(), any(), any(), any(), any());
        }

        @Test
        @DisplayName("Không có quyền VIEW_TAC_VU_QUY_TRINH thì ném AccessDenied")
        void lacksViewPermission() {
            givenTask("facultyFinalApproval", "REVIEW", "staff-1", staff);
            when(permissionGuard.allowed(eq("VIEW_TAC_VU_QUY_TRINH"), any())).thenReturn(false);

            assertThrows(AccessDeniedException.class, () -> service.completeTask("task-1", review(true, "ok")));

            verify(taskService, never()).complete(anyString(), anyMap());
        }

        @Test
        @DisplayName("Sinh viên không thể duyệt task của Khoa")
        void studentCannotCompleteFacultyTask() {
            givenTask("facultyFinalApproval", "REVIEW", "staff-1", student);

            assertThrows(AccessDeniedException.class, () -> service.completeTask("task-1", review(true, "ok")));

            verify(taskService, never()).complete(anyString(), anyMap());
        }

        @Test
        @DisplayName("Người thuộc candidate group nhưng chưa nhận task thì phải claim trước")
        void candidateMustClaimFirst() {
            givenTask("facultyFinalApproval", "REVIEW", null, staff);
            IdentityLink link = mock(IdentityLink.class);
            when(link.getGroupId()).thenReturn("FACULTY_STAFF");
            when(taskService.getIdentityLinksForTask("task-1")).thenReturn(List.of(link));
            stubObject("FROM user_roles ur", Integer.class, 1);

            AccessDeniedException ex = assertThrows(AccessDeniedException.class,
                    () -> service.completeTask("task-1", review(true, "ok")));

            assertThat(ex.getMessage()).contains("nhận tác vụ");
            verify(taskService, never()).complete(anyString(), anyMap());
        }

        @Test
        @DisplayName("Người không thuộc candidate group thì bị từ chối")
        void nonCandidateRejected() {
            givenTask("facultyFinalApproval", "REVIEW", null, staff);
            IdentityLink link = mock(IdentityLink.class);
            when(link.getGroupId()).thenReturn("FACULTY_STAFF");
            when(taskService.getIdentityLinksForTask("task-1")).thenReturn(List.of(link));
            stubObject("FROM user_roles ur", Integer.class, 0);

            AccessDeniedException ex = assertThrows(AccessDeniedException.class,
                    () -> service.completeTask("task-1", review(true, "ok")));

            assertThat(ex.getMessage()).contains("Không thuộc nhóm");
        }

        @Test
        @DisplayName("Thành viên nhóm bị khóa không được nộp")
        void lockedMemberCannotSubmit() {
            givenTask("reviseProposal", "SUBMIT", "student-1", student);
            stubObject("m.locked=true", Integer.class, 1);

            assertThrows(AccessDeniedException.class, () -> service.completeTask("task-1", new HashMap<>()));

            verify(taskService, never()).complete(anyString(), anyMap());
        }

        @Test
        @DisplayName("Chưa đăng nhập thì ném AccessDenied")
        void anonymousRejected() {
            givenTask("facultyFinalApproval", "REVIEW", "staff-1", staff);
            when(currentUserService.getCurrentUser()).thenReturn(Optional.empty());

            assertThrows(AccessDeniedException.class, () -> service.completeTask("task-1", review(true, "ok")));
        }

        @Test
        @DisplayName("Admin cũng phải là assignee (hoặc claim) mới hoàn thành được task của người khác")
        void adminNeedsToHoldTask() {
            givenTask("facultyFinalApproval", "REVIEW", "staff-1", user("admin-1", "ADMIN"));

            assertThrows(AccessDeniedException.class, () -> service.completeTask("task-1", review(true, "ok")));
        }

        @Test
        @DisplayName("Thiếu quyền TASKS_APPROVE khi duyệt thì permissionGuard ném exception")
        void approveRequiresApprovePermission() {
            givenTask("facultyFinalApproval", "REVIEW", "staff-1", staff);
            org.mockito.Mockito.doThrow(new AccessDeniedException("Không đủ quyền"))
                    .when(permissionGuard).require(eq("TASKS_APPROVE"), any());

            assertThrows(AccessDeniedException.class, () -> service.completeTask("task-1", review(true, "ok")));

            verify(taskService, never()).complete(anyString(), anyMap());
        }
    }

    // ---------------------------------------------------------------- task không tồn tại

    @Nested
    @DisplayName("Task không hợp lệ")
    class MissingTask {

        @Test
        @DisplayName("Task không tồn tại thì ném ResourceNotFoundException")
        void unknownTask() {
            when(taskQuery.singleResult()).thenReturn(null);

            ResourceNotFoundException ex = assertThrows(ResourceNotFoundException.class,
                    () -> service.completeTask("missing", review(true, "ok")));

            assertThat(ex.getMessage()).contains("missing");
            verify(taskService, never()).complete(anyString(), anyMap());
            verify(auditLogService, never()).record(any(), any(), any(), any(), any());
        }

        @Test
        @DisplayName("Task không gắn với đề tài nào thì ném ResourceNotFoundException")
        void taskWithoutThesis() {
            givenTask("facultyFinalApproval", "REVIEW", "staff-1", staff);
            when(thesisRepository.findByProcessInstanceId(PROCESS)).thenReturn(Optional.empty());

            assertThrows(ResourceNotFoundException.class, () -> service.completeTask("task-1", review(true, "ok")));

            verify(taskService, never()).complete(anyString(), anyMap());
        }

        @Test
        @DisplayName("Đề tài không tồn tại khi nộp đề cương thì ném ResourceNotFoundException")
        void submitProposalForUnknownThesis() {
            when(thesisRepository.findById("nope")).thenReturn(Optional.empty());

            assertThrows(ResourceNotFoundException.class, () -> service.submitProposal("nope", "nội dung"));
        }
    }

    // ---------------------------------------------------------------- nộp hồ sơ (SUBMIT)

    @Nested
    @DisplayName("Nộp hồ sơ (SUBMIT)")
    class SubmitStep {

        @Test
        @DisplayName("Thiếu nội dung thì ném exception")
        void contentRequired() {
            givenTask("finalReport", "SUBMIT", "student-1", student);

            assertThrows(IllegalArgumentException.class, () -> service.completeTask("task-1", new HashMap<>()));

            verify(taskService, never()).complete(anyString(), anyMap());
        }

        @Test
        @DisplayName("Báo cáo không đính kèm PDF thì ném exception")
        void reportNeedsAttachment() {
            givenTask("finalReport", "SUBMIT", "student-1", student);
            Map<String, Object> vars = new HashMap<>();
            vars.put("content", "Báo cáo cuối kỳ");

            IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                    () -> service.completeTask("task-1", vars));

            assertThat(ex.getMessage()).contains("PDF");
        }

        @Test
        @DisplayName("File đính kèm của đề tài khác bị từ chối")
        void attachmentOfAnotherThesisRejected() {
            givenTask("finalReport", "SUBMIT", "student-1", student);
            Map<String, Object> vars = new HashMap<>();
            vars.put("content", "Báo cáo");
            vars.put("attachmentUrl", "/api/theses/other-thesis/attachments/x.pdf");

            IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                    () -> service.completeTask("task-1", vars));

            assertThat(ex.getMessage()).contains("không thuộc đề tài");
        }

        @Test
        @DisplayName("Nộp báo cáo hợp lệ: lưu bài nộp, complete task và ghi audit")
        void validReportSubmission() {
            givenTask("finalReport", "SUBMIT", "student-1", student);
            givenNextTask("advisorFinalReview", "lect-1");
            Map<String, Object> vars = new HashMap<>();
            vars.put("content", "Báo cáo");
            vars.put("attachmentUrl", "/api/theses/thesis-1/attachments/a.pdf");

            service.completeTask("task-1", vars);

            verify(jdbc).update(contains("INSERT INTO thesis_submissions"), any(Object[].class));
            verify(taskService).complete(eq("task-1"), varsCaptor.capture());
            assertThat(varsCaptor.getValue()).containsEntry("content", "Báo cáo");
            verify(auditLogService).record(eq(PROCESS), eq(student), eq("COMPLETE_TASK"), eq("finalReport"), any());
        }
    }

    // ---------------------------------------------------------------- lịch bảo vệ

    @Nested
    @DisplayName("Xếp lịch bảo vệ")
    class ScheduleDefense {

        @BeforeEach
        void setUp() {
            givenTask("scheduleDefense", "TASK", "staff-1", staff);
        }

        private Map<String, Object> defense(String at, String room, String council) {
            Map<String, Object> vars = new HashMap<>();
            vars.put("defenseAt", at);
            vars.put("room", room);
            vars.put("councilName", council);
            return vars;
        }

        @Test
        @DisplayName("Thiếu phòng hoặc hội đồng thì ném exception")
        void missingFields() {
            assertThrows(IllegalArgumentException.class,
                    () -> service.completeTask("task-1", defense(OffsetDateTime.now().plusDays(3).toString(), " ", "HĐ 1")));
        }

        @Test
        @DisplayName("Lịch trong quá khứ thì ném exception")
        void pastDate() {
            IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                    () -> service.completeTask("task-1", defense(OffsetDateTime.now().minusDays(1).toString(), "P101", "HĐ 1")));

            assertThat(ex.getMessage()).contains("tương lai");
            verify(taskService, never()).complete(anyString(), anyMap());
        }

        @Test
        @DisplayName("Ngày giờ sai định dạng thì ném exception")
        void invalidDate() {
            assertThrows(IllegalArgumentException.class,
                    () -> service.completeTask("task-1", defense("ngày mai", "P101", "HĐ 1")));
        }

        @Test
        @DisplayName("Lịch hợp lệ: lưu lịch, complete task và thông báo lịch bảo vệ")
        void validSchedule() {
            service.completeTask("task-1", defense(OffsetDateTime.now().plusDays(7).toString(), "P101", "HĐ 1"));

            verify(jdbc).update(contains("INSERT INTO defense_schedules"), any(Object[].class));
            verify(taskService).complete(eq("task-1"), anyMap());
            verify(notifications).publish(noticeCaptor.capture());
            assertThat(noticeCaptor.getValue().templateCode()).isEqualTo("DEFENSE_SCHEDULE");
            assertThat(noticeCaptor.getValue().vars()).containsEntry("phong", "P101").containsEntry("hoiDong", "HĐ 1");
        }
    }

    // ---------------------------------------------------------------- đăng ký ĐATN

    @Nested
    @DisplayName("Xác nhận đăng ký ĐATN")
    class RegisterThesis {

        @Test
        @DisplayName("Chỉ sinh viên mới được xác nhận đăng ký")
        void onlyStudentsCanRegister() {
            givenTask("registerThesis", "TASK", "lect-1", lecturer);

            assertThrows(AccessDeniedException.class, () -> service.completeTask("task-1", new HashMap<>()));

            verify(taskService, never()).complete(anyString(), anyMap());
        }
    }
}
