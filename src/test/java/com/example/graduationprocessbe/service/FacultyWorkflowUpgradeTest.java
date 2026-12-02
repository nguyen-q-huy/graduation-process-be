package com.example.graduationprocessbe.service;

import org.flowable.engine.ProcessEngine;
import org.flowable.engine.RuntimeService;
import org.flowable.engine.TaskService;
import org.flowable.engine.migration.ProcessInstanceMigrationBuilder;
import org.flowable.engine.ProcessMigrationService;
import org.flowable.engine.runtime.ProcessInstanceQuery;
import org.flowable.identitylink.api.IdentityLink;
import org.flowable.task.api.Task;
import org.flowable.task.api.TaskQuery;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("FacultyWorkflowUpgrade")
class FacultyWorkflowUpgradeTest {

    @Mock private JdbcTemplate jdbc;
    @Mock private CoreWorkflowService workflows;
    @Mock private ProcessEngine engine;
    @Mock private TaskService tasks;
    @Mock private RuntimeService runtime;
    @Mock private ProcessMigrationService migrationService;
    private ProcessInstanceMigrationBuilder migration;
    private ProcessInstanceQuery instanceQuery;
    private FacultyWorkflowUpgrade upgrade;

    @BeforeEach
    void setUp() {
        upgrade = new FacultyWorkflowUpgrade(jdbc, workflows, engine, tasks);
        migration = mock(ProcessInstanceMigrationBuilder.class, RETURNS_SELF);
        instanceQuery = mock(ProcessInstanceQuery.class, RETURNS_SELF);
        when(engine.getRuntimeService()).thenReturn(runtime);
        when(runtime.createProcessInstanceQuery()).thenReturn(instanceQuery);
        when(engine.getProcessMigrationService()).thenReturn(migrationService);
        when(migrationService.createProcessInstanceMigrationBuilder()).thenReturn(migration);
    }

    private static Map<String, Object> thesis(String id, String process, String status) {
        Map<String, Object> m = new HashMap<>();
        m.put("id", id);
        m.put("process_instance_id", process);
        m.put("current_status", status);
        return m;
    }

    private static Task task(String id, String key) {
        Task t = mock(Task.class);
        when(t.getId()).thenReturn(id);
        when(t.getTaskDefinitionKey()).thenReturn(key);
        return t;
    }

    private void taskList(String process, List<Task> list) {
        TaskQuery query = mock(TaskQuery.class, RETURNS_SELF);
        when(query.list()).thenReturn(list);
        when(tasks.createTaskQuery()).thenReturn(query);
    }

    @Test
    @DisplayName("Đã áp dụng (có bản seed) thì không làm gì thêm")
    void alreadyApplied() {
        when(jdbc.queryForObject(contains("app_seed_versions"), eq(Boolean.class))).thenReturn(true);
        upgrade.apply();
        verify(jdbc).execute(contains("pg_advisory_xact_lock"));
        verify(jdbc, never()).update(anyString(), any(Object[].class));
        verify(workflows, never()).publish(anyString());
    }

    @Test
    @DisplayName("Chưa có process definition thì publish template, không có hồ sơ vẫn cập nhật đợt và ghi seed")
    void publishesWhenNoDefinition() {
        when(jdbc.queryForObject(contains("app_seed_versions"), eq(Boolean.class))).thenReturn(false);
        when(jdbc.queryForObject(contains("process_definition_id FROM workflow_templates"), eq(String.class), any(Object[].class))).thenReturn(null);
        when(workflows.publish("core-template-faculty-v4")).thenReturn("def-new");
        when(jdbc.queryForList(contains("FROM theses WHERE phase_id"), any(Object[].class))).thenReturn(List.of());
        upgrade.apply();
        verify(workflows).publish("core-template-faculty-v4");
        verify(jdbc).update(contains("UPDATE thesis_rounds SET workflow_definition_id"), eq("def-new"), anyString());
        verify(jdbc).update(contains("INSERT INTO app_seed_versions"));
        verify(jdbc, times(2)).update(contains("UPDATE round_step_windows SET step_key"), any(Object[].class));
        verify(jdbc).update(contains("reviseFinalReport"), any(Object[].class));
    }

    @Test
    @DisplayName("Di trú hồ sơ đang chạy: đổi tên bước, chuyển task kiểm tra đạo văn sang Khoa, cập nhật trạng thái")
    void migratesActiveCases() {
        when(jdbc.queryForObject(contains("app_seed_versions"), eq(Boolean.class))).thenReturn(false);
        when(jdbc.queryForObject(contains("process_definition_id FROM workflow_templates"), eq(String.class), any(Object[].class))).thenReturn("def-old");
        when(jdbc.queryForList(contains("FROM theses WHERE phase_id"), any(Object[].class))).thenReturn(List.of(
                thesis("t1", "p1", "councilAccept"),
                thesis("t2", "p2", "submitFaculty"),
                thesis("t3", null, "other")));
        when(instanceQuery.count()).thenReturn(1L, 0L);

        Task council = task("task-1", "councilAccept");
        Task plagiarism = task("task-2", "plagiarismCheck");
        Task unrelated = task("task-3", "other");
        taskList("p1", List.of(council, plagiarism, unrelated));
        IdentityLink committee = mock(IdentityLink.class);
        when(committee.getGroupId()).thenReturn("COMMITTEE");
        IdentityLink other = mock(IdentityLink.class);
        when(other.getGroupId()).thenReturn("OTHER");
        when(tasks.getIdentityLinksForTask("task-2")).thenReturn(List.of(committee, other));

        upgrade.apply();

        verify(migration, times(1)).addActivityMigrationMapping(any(org.flowable.engine.migration.ActivityMigrationMapping.OneToOneMapping.class));
        verify(migration).migrate("p1");
        verify(migration, never()).migrate("p2");
        verify(plagiarism).setAssignee(null);
        verify(tasks).saveTask(plagiarism);
        verify(tasks).deleteCandidateGroup("task-2", "COMMITTEE");
        verify(tasks, never()).deleteCandidateGroup("task-2", "OTHER");
        verify(tasks).addCandidateGroup("task-2", "FACULTY_STAFF");
        verify(council, never()).setAssignee(any());
        verify(jdbc).update(contains("UPDATE theses SET current_status"), eq("plagiarismCheck"), eq("t1"));
        verify(jdbc, never()).update(contains("UPDATE theses SET current_status"), eq("submitFaculty"), eq("t2"));
        verify(jdbc).update(contains("INSERT INTO app_seed_versions"));
    }
}
