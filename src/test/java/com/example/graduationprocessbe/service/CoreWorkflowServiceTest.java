package com.example.graduationprocessbe.service;

import com.example.graduationprocessbe.entity.User;
import org.flowable.bpmn.converter.BpmnXMLConverter;
import org.flowable.bpmn.model.BpmnModel;
import org.flowable.bpmn.model.ExclusiveGateway;
import org.flowable.bpmn.model.SequenceFlow;
import org.flowable.bpmn.model.UserTask;
import org.flowable.engine.RepositoryService;
import org.flowable.engine.TaskService;
import org.flowable.engine.repository.Deployment;
import org.flowable.engine.repository.DeploymentBuilder;
import org.flowable.engine.repository.ProcessDefinition;
import org.flowable.engine.repository.ProcessDefinitionQuery;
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
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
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
@DisplayName("CoreWorkflowService")
class CoreWorkflowServiceTest {

    @Mock private JdbcTemplate jdbc;
    @Mock private RepositoryService repositoryService;
    @Mock private TaskService taskService;
    @Mock private CurrentUserService currentUserService;
    @InjectMocks private CoreWorkflowService service;

    private static Map<String, Object> row(Object... keyValues) {
        Map<String, Object> map = new HashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) map.put((String) keyValues[i], keyValues[i + 1]);
        return map;
    }

    private static Map<String, Object> step(String key, String label, String kind, String role, String rejectKey) {
        return row("step_key", key, "label", label, "kind", kind, "assignee_role", role, "reject_key", rejectKey);
    }

    private static User user(String id, String type) {
        User u = new User();
        u.setId(id);
        u.setUserType(type);
        return u;
    }

    // ---------------------------------------------------------------- buildBpmn (qua publish)

    @Nested
    @DisplayName("buildBpmn (qua publish)")
    class BuildBpmn {

        private ArgumentCaptor<String> xmlCaptor;
        private ArgumentCaptor<String> fileNameCaptor;
        private List<Map<String, Object>> steps;

        @BeforeEach
        void setUp() {
            steps = new ArrayList<>(List.of(
                    step("submitProposal", "Sinh viên nộp đề cương", "SUBMIT", "STUDENT", null),
                    step("reviewProposal", "Khoa duyệt", "REVIEW", "FACULTY_STAFF", "submitProposal"),
                    step("advisorSignature", "GV ký \"xác nhận\" & duyệt <đề cương>", "REVIEW", "LECTURER", "submitProposal"),
                    step("registerThesis", "Đăng ký ĐATN", "TASK", "STUDENT", null)));
            givenDraftTemplate(steps);
            xmlCaptor = ArgumentCaptor.forClass(String.class);
            fileNameCaptor = ArgumentCaptor.forClass(String.class);
        }

        private DeploymentBuilder givenDraftTemplate(List<Map<String, Object>> templateSteps) {
            when(jdbc.queryForObject(contains("SELECT status FROM workflow_templates"), eq(String.class), any(Object[].class)))
                    .thenReturn("DRAFT");
            when(jdbc.queryForList(contains("FROM workflow_steps WHERE template_id"), any(Object[].class)))
                    .thenReturn(templateSteps);
            DeploymentBuilder builder = mock(DeploymentBuilder.class, RETURNS_SELF);
            Deployment deployment = mock(Deployment.class);
            when(deployment.getId()).thenReturn("dep-1");
            when(builder.deploy()).thenReturn(deployment);
            when(repositoryService.createDeployment()).thenReturn(builder);
            ProcessDefinitionQuery query = mock(ProcessDefinitionQuery.class, RETURNS_SELF);
            ProcessDefinition definition = mock(ProcessDefinition.class);
            when(definition.getId()).thenReturn("def-1");
            when(query.singleResult()).thenReturn(definition);
            when(repositoryService.createProcessDefinitionQuery()).thenReturn(query);
            return builder;
        }

        private BpmnModel publishAndParse() {
            DeploymentBuilder builder = repositoryService.createDeployment();
            String definitionId = service.publish("tpl-1");
            assertThat(definitionId).isEqualTo("def-1");
            verify(builder).addString(fileNameCaptor.capture(), xmlCaptor.capture());
            String xml = xmlCaptor.getValue();
            return new BpmnXMLConverter().convertToBpmnModel(
                    () -> new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)), false, false);
        }

        @Test
        @DisplayName("XML sinh ra parse được bằng BpmnXMLConverter và có process thực thi được")
        void generatedXmlIsParsable() {
            BpmnModel model = publishAndParse();

            assertThat(model.getMainProcess()).isNotNull();
            assertThat(model.getMainProcess().isExecutable()).isTrue();
            assertThat(model.getMainProcess().getId()).isEqualTo("graduation_tpl1");
            assertThat(fileNameCaptor.getValue()).isEqualTo("graduation_tpl1.bpmn20.xml");
            assertThat(model.getMainProcess().getFlowElement("start")).isNotNull();
            assertThat(model.getMainProcess().getFlowElement("end")).isNotNull();
        }

        @Test
        @DisplayName("Mỗi bước có đúng một userTask với id và tên tương ứng (đã escape ký tự đặc biệt)")
        void oneUserTaskPerStep() {
            BpmnModel model = publishAndParse();

            List<UserTask> tasks = model.getMainProcess().findFlowElementsOfType(UserTask.class);
            assertThat(tasks).extracting(UserTask::getId)
                    .containsExactly("submitProposal", "reviewProposal", "advisorSignature", "registerThesis");
            assertThat(tasks).filteredOn(t -> t.getId().equals("advisorSignature"))
                    .singleElement()
                    .extracting(UserTask::getName)
                    .isEqualTo("GV ký \"xác nhận\" & duyệt <đề cương>");
        }

        @Test
        @DisplayName("Vai trò được ánh xạ: STUDENT → candidateUsers, LECTURER → assignee, role khác → candidateGroups")
        void rolesMapToFlowableIdentities() {
            BpmnModel model = publishAndParse();

            UserTask student = (UserTask) model.getMainProcess().getFlowElement("submitProposal");
            UserTask faculty = (UserTask) model.getMainProcess().getFlowElement("reviewProposal");
            UserTask lecturer = (UserTask) model.getMainProcess().getFlowElement("advisorSignature");
            assertThat(student.getCandidateUsers()).containsExactly("${studentId}");
            assertThat(faculty.getCandidateGroups()).containsExactly("FACULTY_STAFF");
            assertThat(lecturer.getAssignee()).isEqualTo("${lecturerId}");
        }

        @Test
        @DisplayName("Mỗi bước REVIEW có exclusiveGateway với điều kiện ${approved == true} / ${approved == false}")
        void reviewStepsHaveExclusiveGatewayOnApproved() {
            BpmnModel model = publishAndParse();

            List<ExclusiveGateway> gateways = model.getMainProcess().findFlowElementsOfType(ExclusiveGateway.class);
            assertThat(gateways).extracting(ExclusiveGateway::getId)
                    .containsExactlyInAnyOrder("gate_reviewProposal", "gate_advisorSignature");
            for (ExclusiveGateway gateway : gateways) {
                List<SequenceFlow> outgoing = gateway.getOutgoingFlows();
                assertThat(outgoing).extracting(SequenceFlow::getConditionExpression)
                        .containsExactlyInAnyOrder("${approved == true}", "${approved == false}");
            }
        }

        @Test
        @DisplayName("Nhánh duyệt đi tiếp bước sau, nhánh từ chối quay về reject_key")
        void approveAndRejectBranchesTarget() {
            BpmnModel model = publishAndParse();

            ExclusiveGateway gateway = (ExclusiveGateway) model.getMainProcess().getFlowElement("gate_reviewProposal");
            Map<String, String> targetByCondition = new HashMap<>();
            gateway.getOutgoingFlows().forEach(f -> targetByCondition.put(f.getConditionExpression(), f.getTargetRef()));
            assertThat(targetByCondition)
                    .containsEntry("${approved == true}", "advisorSignature")
                    .containsEntry("${approved == false}", "submitProposal");
        }

        @Test
        @DisplayName("Bước SUBMIT/TASK không có gateway; bước cuối nối tới end; start nối tới bước đầu")
        void nonReviewStepsFlowStraight() {
            BpmnModel model = publishAndParse();

            assertThat(model.getMainProcess().getFlowElement("gate_submitProposal")).isNull();
            assertThat(model.getMainProcess().getFlowElement("gate_registerThesis")).isNull();
            assertThat(model.getMainProcess().getFlowElement("f_registerThesis_end")).isNotNull();
            SequenceFlow startFlow = (SequenceFlow) model.getMainProcess().getFlowElement("f_start_submitProposal");
            assertThat(startFlow.getTargetRef()).isEqualTo("submitProposal");
        }

        @Test
        @DisplayName("Mỗi userTask gắn task listener tính hạn (coreTaskDeadlineListener)")
        void everyTaskHasDeadlineListener() {
            BpmnModel model = publishAndParse();

            for (UserTask task : model.getMainProcess().findFlowElementsOfType(UserTask.class)) {
                assertThat(task.getTaskListeners()).hasSize(1);
                assertThat(task.getTaskListeners().getFirst().getEvent()).isEqualTo("create");
                assertThat(task.getTaskListeners().getFirst().getImplementation()).isEqualTo("${coreTaskDeadlineListener}");
            }
        }

        @Test
        @DisplayName("Sau khi deploy, template được cập nhật sang PUBLISHED với process definition id")
        void marksTemplatePublished() {
            publishAndParse();

            verify(jdbc).update(contains("UPDATE workflow_templates SET status='PUBLISHED'"), eq("def-1"), eq("tpl-1"));
        }

        @Test
        @DisplayName("Template đã công bố thì không publish lại")
        void alreadyPublishedFails() {
            when(jdbc.queryForObject(contains("SELECT status FROM workflow_templates"), eq(String.class), any(Object[].class)))
                    .thenReturn("PUBLISHED");

            assertThrows(IllegalArgumentException.class, () -> service.publish("tpl-1"));

            verify(repositoryService, never()).createDeployment();
        }

        @Test
        @DisplayName("Quy trình dưới 2 bước thì không publish")
        void tooFewStepsFails() {
            when(jdbc.queryForList(contains("FROM workflow_steps WHERE template_id"), any(Object[].class)))
                    .thenReturn(new ArrayList<>(List.of(step("submitProposal", "Nộp", "SUBMIT", "STUDENT", null))));

            assertThrows(IllegalArgumentException.class, () -> service.publish("tpl-1"));

            verify(repositoryService, never()).createDeployment();
        }

        @Test
        @DisplayName("Quy trình không bắt đầu bằng bước SV nộp đề cương thì không publish")
        void mustStartWithStudentSubmitProposal() {
            when(jdbc.queryForList(contains("FROM workflow_steps WHERE template_id"), any(Object[].class)))
                    .thenReturn(new ArrayList<>(List.of(
                            step("reviewProposal", "Duyệt", "REVIEW", "FACULTY_STAFF", "reviewProposal"),
                            step("registerThesis", "Đăng ký", "TASK", "STUDENT", null))));

            assertThrows(IllegalArgumentException.class, () -> service.publish("tpl-1"));

            verify(repositoryService, never()).createDeployment();
        }

        @Test
        @DisplayName("Bước REVIEW thiếu nhánh yêu cầu sửa thì không publish")
        void reviewWithoutRejectBranchFails() {
            when(jdbc.queryForList(contains("FROM workflow_steps WHERE template_id"), any(Object[].class)))
                    .thenReturn(new ArrayList<>(List.of(
                            step("submitProposal", "Nộp", "SUBMIT", "STUDENT", null),
                            step("reviewProposal", "Duyệt", "REVIEW", "FACULTY_STAFF", null))));

            IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> service.publish("tpl-1"));

            assertThat(ex.getMessage()).contains("nhánh yêu cầu sửa");
        }

        @Test
        @DisplayName("Nhánh từ chối trỏ tới bước không tồn tại thì không publish")
        void rejectBranchToUnknownStepFails() {
            when(jdbc.queryForList(contains("FROM workflow_steps WHERE template_id"), any(Object[].class)))
                    .thenReturn(new ArrayList<>(List.of(
                            step("submitProposal", "Nộp", "SUBMIT", "STUDENT", null),
                            step("reviewProposal", "Duyệt", "REVIEW", "FACULTY_STAFF", "ghostStep"))));

            assertThrows(IllegalArgumentException.class, () -> service.publish("tpl-1"));

            verify(repositoryService, never()).createDeployment();
        }
    }

    // ---------------------------------------------------------------- overdueTasks

    @Nested
    @DisplayName("overdueTasks")
    class OverdueTasks {

        private TaskQuery taskQuery;

        @BeforeEach
        void setUp() {
            taskQuery = mock(TaskQuery.class, RETURNS_SELF);
            when(taskService.createTaskQuery()).thenReturn(taskQuery);
        }

        private Task overdueTask(String id, String processId, Date due) {
            Task task = mock(Task.class);
            when(task.getId()).thenReturn(id);
            when(task.getName()).thenReturn("Bước " + id);
            when(task.getProcessInstanceId()).thenReturn(processId);
            when(task.getDueDate()).thenReturn(due);
            return task;
        }

        private void givenOverdue(Task... tasks) {
            List<Task> list = List.of(tasks);
            when(taskQuery.list()).thenReturn(list);
        }

        private void givenThesisOf(String processId, String thesisId, String phaseId) {
            lenient().when(jdbc.queryForList(contains("FROM theses t JOIN users s"), eq(processId)))
                    .thenReturn(List.of(row("id", thesisId, "title", "Đề tài " + thesisId, "phase_id", phaseId,
                            "student_name", "SV " + thesisId, "lecturer_name", "GV " + thesisId)));
        }

        private void givenFacultyRoleCount(int count) {
            lenient().when(jdbc.queryForObject(contains("FROM user_roles ur"), eq(Integer.class), any(Object[].class)))
                    .thenReturn(count);
        }

        @Test
        @DisplayName("Chỉ truy vấn task đang active có hạn trước thời điểm hiện tại")
        void queriesOnlyActiveTasksDueBeforeNow() {
            when(currentUserService.getCurrentUser()).thenReturn(Optional.of(user("admin-1", "ADMIN")));
            when(taskQuery.list()).thenReturn(List.of());
            Instant before = Instant.now();

            List<Map<String, Object>> result = service.overdueTasks();

            ArgumentCaptor<Date> due = ArgumentCaptor.forClass(Date.class);
            verify(taskQuery).active();
            verify(taskQuery).taskDueBefore(due.capture());
            assertThat(due.getValue().toInstant()).isBetween(before.minusSeconds(1), Instant.now().plusSeconds(1));
            assertThat(result).isEmpty();
        }

        @Test
        @DisplayName("Admin thấy mọi task quá hạn kèm thông tin đề tài, tên task và hạn")
        void adminSeesAllOverdueTasks() {
            Date due = Date.from(Instant.now().minus(Duration.ofDays(2)));
            when(currentUserService.getCurrentUser()).thenReturn(Optional.of(user("admin-1", "ADMIN")));
            givenOverdue(overdueTask("t1", "p1", due), overdueTask("t2", "p2", due));
            givenThesisOf("p1", "thesis-1", "round-1");
            givenThesisOf("p2", "thesis-2", "round-2");

            List<Map<String, Object>> result = service.overdueTasks();

            assertThat(result).hasSize(2);
            assertThat(result.getFirst())
                    .containsEntry("task_id", "t1")
                    .containsEntry("task_name", "Bước t1")
                    .containsEntry("due_date", due)
                    .containsEntry("id", "thesis-1")
                    .containsEntry("student_name", "SV thesis-1");
            verify(jdbc, never()).queryForObject(anyString(), eq(Integer.class), any(Object[].class));
        }

        @Test
        @DisplayName("Task không gắn với đề tài nào thì bị loại")
        void skipsTasksWithoutThesis() {
            Date due = Date.from(Instant.now().minus(Duration.ofDays(1)));
            when(currentUserService.getCurrentUser()).thenReturn(Optional.of(user("admin-1", "ADMIN")));
            givenOverdue(overdueTask("t1", "p1", due), overdueTask("orphan", "p-none", due));
            givenThesisOf("p1", "thesis-1", "round-1");
            when(jdbc.queryForList(contains("FROM theses t JOIN users s"), eq("p-none"))).thenReturn(List.of());

            List<Map<String, Object>> result = service.overdueTasks();

            assertThat(result).extracting(r -> r.get("task_id")).containsExactly("t1");
        }

        @Test
        @DisplayName("Cán bộ Khoa chỉ thấy task thuộc đợt mà mình có vai trò FACULTY_STAFF")
        void facultyStaffOnlySeesOwnRounds() {
            Date due = Date.from(Instant.now().minus(Duration.ofDays(1)));
            when(currentUserService.getCurrentUser()).thenReturn(Optional.of(user("staff-1", "FACULTY_STAFF")));
            givenOverdue(overdueTask("t1", "p1", due), overdueTask("t2", "p2", due));
            givenThesisOf("p1", "thesis-1", "round-1");
            givenThesisOf("p2", "thesis-2", "round-2");
            when(jdbc.queryForObject(contains("FROM user_roles ur"), eq(Integer.class), eq("staff-1"), eq("round-1"))).thenReturn(1);
            when(jdbc.queryForObject(contains("FROM user_roles ur"), eq(Integer.class), eq("staff-1"), eq("round-2"))).thenReturn(0);

            List<Map<String, Object>> result = service.overdueTasks();

            assertThat(result).extracting(r -> r.get("task_id")).containsExactly("t1");
        }

        @Test
        @DisplayName("Người dùng không có vai trò Khoa thì không thấy task nào")
        void usersWithoutFacultyRoleSeeNothing() {
            Date due = Date.from(Instant.now().minus(Duration.ofDays(1)));
            when(currentUserService.getCurrentUser()).thenReturn(Optional.of(user("student-1", "STUDENT")));
            givenOverdue(overdueTask("t1", "p1", due));
            givenThesisOf("p1", "thesis-1", "round-1");
            givenFacultyRoleCount(0);

            assertThat(service.overdueTasks()).isEmpty();
        }

        @Test
        @DisplayName("Kết quả null từ DB được coi là không có quyền")
        void nullRoleCountMeansNoAccess() {
            Date due = Date.from(Instant.now().minus(Duration.ofDays(1)));
            when(currentUserService.getCurrentUser()).thenReturn(Optional.of(user("staff-1", "FACULTY_STAFF")));
            givenOverdue(overdueTask("t1", "p1", due));
            givenThesisOf("p1", "thesis-1", "round-1");

            assertThat(service.overdueTasks()).isEmpty();
        }

        @Test
        @DisplayName("Chưa đăng nhập thì ném exception")
        void requiresCurrentUser() {
            when(currentUserService.getCurrentUser()).thenReturn(Optional.empty());

            assertThrows(java.util.NoSuchElementException.class, () -> service.overdueTasks());

            verify(taskService, never()).createTaskQuery();
        }
    }
}
