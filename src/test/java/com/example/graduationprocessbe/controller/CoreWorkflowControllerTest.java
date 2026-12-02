package com.example.graduationprocessbe.controller;

import com.example.graduationprocessbe.entity.User;
import com.example.graduationprocessbe.service.CoreWorkflowService;
import com.example.graduationprocessbe.service.CurrentUserService;
import com.example.graduationprocessbe.service.RoundMailManagementService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("CoreWorkflowController")
class CoreWorkflowControllerTest {

    @Mock private CoreWorkflowService core;
    @Mock private RoundMailManagementService roundMail;
    @Mock private CurrentUserService currentUser;
    private CoreWorkflowController controller;

    private final LocalDate d1 = LocalDate.of(2025, 9, 1);
    private final LocalDate d2 = LocalDate.of(2026, 8, 31);
    private final OffsetDateTime t1 = OffsetDateTime.parse("2025-10-01T00:00:00Z");
    private final OffsetDateTime t2 = OffsetDateTime.parse("2025-11-01T00:00:00Z");

    @BeforeEach
    void setUp() {
        controller = new CoreWorkflowController(core, roundMail, currentUser, JsonMapper.builder().build());
    }

    private static Map<String, Object> row(Object... kv) {
        Map<String, Object> m = new java.util.HashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }

    @Test
    @DisplayName("Các endpoint đọc trả về dữ liệu service bọc trong ApiResponseWrapper")
    void readEndpoints() {
        List<Map<String, Object>> data = List.of(row("a", 1));
        when(core.years()).thenReturn(data);
        when(core.semesters()).thenReturn(data);
        when(core.rounds()).thenReturn(data);
        when(core.roundSteps("r")).thenReturn(data);
        when(core.overdueTasks()).thenReturn(data);
        when(core.lecturers("r")).thenReturn(data);
        when(core.windows("r")).thenReturn(data);
        when(core.lecturerCandidates()).thenReturn(data);
        when(core.studentCandidates("r")).thenReturn(data);
        when(core.templates()).thenReturn(data);
        when(core.steps("t")).thenReturn(data);
        when(roundMail.recipientStudents("r")).thenReturn(data);
        when(roundMail.campaigns("r")).thenReturn(data);
        when(roundMail.deliveries("r")).thenReturn(data);
        when(roundMail.settings("r")).thenReturn(row("x", 1));
        assertThat(controller.years().getBody().getData()).isSameAs(data);
        assertThat(controller.semesters().getBody().getData()).isSameAs(data);
        assertThat(controller.rounds().getBody().getData()).isSameAs(data);
        assertThat(controller.roundSteps("r").getBody().getData()).isSameAs(data);
        assertThat(controller.overdue().getBody().getData()).isSameAs(data);
        assertThat(controller.lecturers("r").getBody().getData()).isSameAs(data);
        assertThat(controller.windows("r").getBody().getData()).isSameAs(data);
        assertThat(controller.lecturerCandidates().getBody().getData()).isSameAs(data);
        assertThat(controller.studentCandidates("r").getBody().getData()).isSameAs(data);
        assertThat(controller.templates().getBody().getData()).isSameAs(data);
        assertThat(controller.steps("t").getBody().getData()).isSameAs(data);
        assertThat(controller.recipientStudents("r").getBody().getData()).isSameAs(data);
        assertThat(controller.mailCampaigns("r").getBody().getData()).isSameAs(data);
        assertThat(controller.mailDeliveries("r").getBody().getData()).isSameAs(data);
        assertThat(controller.mailSettings("r").getBody().getData()).containsEntry("x", 1);
        assertThat(controller.years().getStatusCode().is2xxSuccessful()).isTrue();
    }

    @Test
    @DisplayName("Các endpoint mail ủy quyền cho RoundMailManagementService")
    void mailEndpoints() {
        var campaign = new RoundMailManagementService.CampaignRequest("s", "m", t1, "ALL", "k", "NORMAL", null, null, "SEND", null);
        var reminder = new RoundMailManagementService.ReminderInput(1, 2, 3);
        when(currentUser.getCurrentUser()).thenReturn(Optional.of(newUser("me")));
        when(roundMail.schedule("r", campaign, "me")).thenReturn("camp-1");
        when(roundMail.preview("r", campaign)).thenReturn(row("p", 1));

        controller.saveRecipientStudents("r", new CoreWorkflowController.RecipientStudentsInput(List.of("u1")));
        controller.saveMailSettings("r", new CoreWorkflowController.MailSettingsInput(4, 5));
        controller.saveReminder("r", "k", reminder);
        controller.cancelMail("r", "c1");

        assertThat(controller.scheduleMail("r", campaign).getBody().getData()).isEqualTo("camp-1");
        assertThat(controller.previewMail("r", campaign).getBody().getData()).containsEntry("p", 1);
        verify(roundMail).saveRecipientStudents("r", List.of("u1"));
        verify(roundMail).saveSettings("r", 4, 5);
        verify(roundMail).saveReminder("r", "k", reminder);
        verify(roundMail).cancel("r", "c1");

        when(currentUser.getCurrentUser()).thenReturn(Optional.empty());
        controller.scheduleMail("r", campaign);
        verify(roundMail).schedule("r", campaign, null);
    }

    private static User newUser(String id) {
        User u = new User();
        u.setId(id);
        return u;
    }

    @Test
    @DisplayName("Các endpoint ghi chuyển tham số đúng cho CoreWorkflowService")
    void writeEndpoints() {
        controller.year(new CoreWorkflowController.YearInput("2025-2026", 2025, d1, d2));
        verify(core).createYear("2025-2026", 2025, d1, d2);
        controller.semester(new CoreWorkflowController.SemesterInput("y", 1, d1, d2));
        verify(core).createSemester("y", 1, d1, d2);
        controller.updateYear("y", new CoreWorkflowController.YearInput("2025-2026", 2025, d1, d2));
        verify(core).updateYear("y", "2025-2026", 2025, d1, d2);
        controller.updateSemester("s", new CoreWorkflowController.SemesterInput("y", 2, d1, d2));
        verify(core).updateSemester("s", "y", 2, d1, d2);
        controller.addLecturer("r", new CoreWorkflowController.LecturerInput("l", "o"));
        verify(core).addLecturer("r", "l", "o");
        controller.removeLecturer("r", "l");
        verify(core).removeLecturer("r", "l");
        controller.window("r", new CoreWorkflowController.WindowInput("k", t1, t2));
        verify(core).setWindow("r", "k", t1, t2);
        controller.assign("r", new CoreWorkflowController.TemplateInput("t"));
        verify(core).assignTemplate("r", "t");
        var steps = List.of(new CoreWorkflowService.StepInput("a", "A", "SUBMIT", "STUDENT", null, null, null, null, null, null));
        controller.replaceSteps("t", steps);
        verify(core).replaceSteps("t", steps);
        when(core.createDraft("n", "src")).thenReturn("new-id");
        when(core.publish("t")).thenReturn("def-1");
        assertThat(controller.draft(new CoreWorkflowController.DraftInput("n", "src")).getBody().getData()).isEqualTo("new-id");
        assertThat(controller.publish("t").getBody().getData()).isEqualTo("def-1");
    }

    @Test
    @DisplayName("round: active null mặc định true; updateRound bắt buộc active")
    void roundEndpoints() {
        controller.round(new CoreWorkflowController.RoundInput("c", "n", "s", null, t1, t2));
        verify(core).createRound("c", "n", "s", t1, t2, true);
        controller.round(new CoreWorkflowController.RoundInput("c", "n", "s", false, t1, t2));
        verify(core).createRound("c", "n", "s", t1, t2, false);
        controller.updateRound("r", new CoreWorkflowController.RoundInput("c", "n2", "s", true, t1, t2));
        verify(core).updateRound("r", "n2", true, "s", t1, t2);
        var ex = assertThrows(IllegalArgumentException.class,
                () -> controller.updateRound("r", new CoreWorkflowController.RoundInput("c", "n", "s", null, t1, t2)));
        assertThat(ex.getMessage()).contains("Mở hoặc Đóng");
    }

    @Test
    @DisplayName("stepConfig: lưu cấu hình khi không xung đột tag")
    void stepConfigSaves() {
        when(core.steps("t")).thenReturn(List.of(
                row("step_key", "other", "label", "Khác", "config", "{\"fields\":[{\"tag\":\"name\",\"type\":\"text\"}]}"),
                row("step_key", "self", "label", "Chính", "config", "{\"fields\":[{\"tag\":\"name\",\"type\":\"number\"}]}"),
                row("step_key", "noconf", "label", "Không", "config", null)));
        when(core.tagsWithData("t", "self")).thenReturn(new java.util.HashSet<>());
        Map<String, Object> config = Map.of("fields", List.of(
                Map.of("tag", "name", "type", "text"), Map.of("tag", "", "type", "x"), "not-a-map", Map.of("type", "x")));
        controller.stepConfig("t", "self", config);
        verify(core).updateStepConfig(org.mockito.ArgumentMatchers.eq("t"), org.mockito.ArgumentMatchers.eq("self"), anyString());
    }

    @Test
    @DisplayName("stepConfig: không có fields thì bỏ qua kiểm tra tag")
    void stepConfigWithoutFields() {
        when(core.tagsWithData("t", "self")).thenReturn(new java.util.HashSet<>());
        controller.stepConfig("t", "self", Map.of("title", "x"));
        verify(core, never()).steps(anyString());
        verify(core).updateStepConfig("t", "self", "{\"title\":\"x\"}");
    }

    @Test
    @DisplayName("stepConfig: cùng tag khác loại ở bước khác bị từ chối")
    void stepConfigTypeConflict() {
        when(core.steps("t")).thenReturn(List.of(
                row("step_key", "other", "label", "Khác", "config", "{\"fields\":[{\"tag\":\"name\",\"type\":\"text\"}]}")));
        Map<String, Object> config = Map.of("fields", List.of(Map.of("tag", "name", "type", "number")));
        var ex = assertThrows(IllegalArgumentException.class, () -> controller.stepConfig("t", "self", config));
        assertThat(ex.getMessage()).contains("Tag name").contains("Khác");
        verify(core, never()).updateStepConfig(anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("stepConfig: không được xóa/đổi tag đã có dữ liệu sinh viên")
    void stepConfigLockedTags() {
        when(core.steps("t")).thenReturn(List.of());
        when(core.tagsWithData("t", "self")).thenReturn(new java.util.HashSet<>(Set.of("old")));
        Map<String, Object> config = Map.of("fields", List.of(Map.of("tag", "new", "type", "text")));
        var ex = assertThrows(IllegalArgumentException.class, () -> controller.stepConfig("t", "self", config));
        assertThat(ex.getMessage()).contains("old").contains("đã có dữ liệu");
        verify(core, never()).updateStepConfig(anyString(), anyString(), any());
    }
}
