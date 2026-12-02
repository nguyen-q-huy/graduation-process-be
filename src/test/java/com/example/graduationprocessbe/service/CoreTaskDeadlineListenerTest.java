package com.example.graduationprocessbe.service;

import org.flowable.task.service.delegate.DelegateTask;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("CoreTaskDeadlineListener")
class CoreTaskDeadlineListenerTest {

    @Mock private JdbcTemplate jdbc;
    @Mock private DelegateTask task;
    @InjectMocks private CoreTaskDeadlineListener listener;

    @Test
    @DisplayName("Bước có due_days thì đặt hạn = hiện tại + số ngày")
    void setsDueDate() {
        when(task.getProcessDefinitionId()).thenReturn("def");
        when(task.getTaskDefinitionKey()).thenReturn("step");
        when(jdbc.queryForList(contains("due_days"), eq(Integer.class), any(Object[].class))).thenReturn(List.of(7));
        listener.notify(task);
        ArgumentCaptor<Date> due = ArgumentCaptor.forClass(Date.class);
        verify(task).setDueDate(due.capture());
        Duration diff = Duration.between(Instant.now(), due.getValue().toInstant());
        assertThat(diff).isBetween(Duration.ofDays(7).minusMinutes(1), Duration.ofDays(7).plusMinutes(1));
    }

    @Test
    @DisplayName("Bước không cấu hình due_days thì không đặt hạn")
    void noDueDate() {
        when(jdbc.queryForList(contains("due_days"), eq(Integer.class), any(Object[].class))).thenReturn(List.of());
        listener.notify(task);
        verify(task, never()).setDueDate(any());
    }
}
