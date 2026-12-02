package com.example.graduationprocessbe.service.impl;

import com.example.graduationprocessbe.dto.PageResponse;
import com.example.graduationprocessbe.dto.request.CreateAuditLogRequest;
import com.example.graduationprocessbe.dto.response.AuditLogResponse;
import com.example.graduationprocessbe.entity.AuditLog;
import com.example.graduationprocessbe.entity.User;
import com.example.graduationprocessbe.exception.ApplicationException;
import com.example.graduationprocessbe.exception.ResourceNotFoundException;
import com.example.graduationprocessbe.mapper.UserMapper;
import com.example.graduationprocessbe.mapper.UserMapperImpl;
import com.example.graduationprocessbe.repository.AuditLogRepository;
import com.example.graduationprocessbe.repository.UserRepository;
import com.example.graduationprocessbe.service.CurrentUserService;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.criteria.Root;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("AuditLogServiceImpl")
class AuditLogServiceImplTest {
    @Mock AuditLogRepository repository;
    @Mock UserRepository userRepository;
    @Mock CurrentUserService currentUser;
    UserMapper userMapper = new UserMapperImpl();
    JsonMapper json = JsonMapper.builder().build();

    AuditLogServiceImpl service() {
        when(repository.save(any(AuditLog.class))).thenAnswer(i -> i.getArgument(0));
        return new AuditLogServiceImpl(repository, userRepository, userMapper, json, currentUser);
    }

    User actor() {
        User u = new User();
        u.setId("u1");
        u.setUsername("alice");
        return u;
    }

    CreateAuditLogRequest req(String payload) {
        CreateAuditLogRequest r = new CreateAuditLogRequest();
        r.setProcessInstanceId("p1");
        r.setActionName("A");
        r.setStepName("S");
        r.setPayload(payload);
        return r;
    }

    @Test
    @DisplayName("create với payload JSON hợp lệ")
    void createOk() {
        when(currentUser.getCurrentUser()).thenReturn(Optional.of(actor()));
        AuditLogResponse r = service().create(req("{\"a\":1}"));
        assertEquals("{\"a\":1}", r.getPayload());
        assertEquals("alice", r.getActor().getUsername());
    }

    @Test
    @DisplayName("create không payload / payload trống")
    void createNoPayload() {
        when(currentUser.getCurrentUser()).thenReturn(Optional.of(actor()));
        AuditLogServiceImpl s = service();
        assertNull(s.create(req(null)).getPayload());
        assertNull(s.create(req("  ")).getPayload());
    }

    @Test
    @DisplayName("create với payload sai JSON thì lỗi")
    void createInvalid() {
        when(currentUser.getCurrentUser()).thenReturn(Optional.of(actor()));
        AuditLogServiceImpl s = service();
        ApplicationException ex = assertThrows(ApplicationException.class, () -> s.create(req("not json")));
        assertEquals("INVALID_PAYLOAD", ex.getErrorCode());
    }

    @Test
    @DisplayName("record với null, Map và object bất kỳ")
    void record() {
        AuditLogServiceImpl s = service();
        s.record("p", null, "A", "S", null);
        s.record("p", actor(), "A", "S", Map.of("k", "v"));
        s.record("p", actor(), "A", "S", new Dto("x"));
        ArgumentCaptor<AuditLog> cap = ArgumentCaptor.forClass(AuditLog.class);
        verify(repository, times(3)).save(cap.capture());
        assertNull(cap.getAllValues().get(0).getPayload());
        assertEquals("v", cap.getAllValues().get(1).getPayload().get("k"));
        assertEquals("x", cap.getAllValues().get(2).getPayload().get("name"));
    }

    public record Dto(String name) {}

    @Test
    @DisplayName("getById tìm thấy và không tìm thấy")
    void getById() {
        AuditLog log = new AuditLog();
        log.setId("l1");
        when(repository.findById("l1")).thenReturn(Optional.of(log));
        when(repository.findById("x")).thenReturn(Optional.empty());
        AuditLogServiceImpl s = service();
        AuditLogResponse r = s.getById("l1");
        assertEquals("l1", r.getId());
        assertNull(r.getActor());
        assertThrows(ResourceNotFoundException.class, () -> s.getById("x"));
    }

    @Test
    @DisplayName("search với mọi bộ lọc, thực thi Specification")
    void search() {
        AuditLog log = new AuditLog();
        when(repository.findAll(any(Specification.class), any(Pageable.class))).thenReturn(new PageImpl<>(List.of(log)));
        AuditLogServiceImpl s = service();
        LocalDateTime now = LocalDateTime.now();

        PageResponse<AuditLogResponse> all = s.search("p", "u", "A", now, now, 1, 10, "stepName", "asc");
        PageResponse<AuditLogResponse> none = s.search(" ", "", null, null, null, 1, 10, null, null);

        assertEquals(1, all.getContent().size());
        assertEquals(1, none.getContent().size());

        ArgumentCaptor<Specification<AuditLog>> cap = ArgumentCaptor.forClass(Specification.class);
        verify(repository, times(2)).findAll(cap.capture(), any(Pageable.class));
        Root<AuditLog> root = mock(Root.class);
        Path<Object> path = mock(Path.class);
        when(root.get(anyString())).thenReturn(path);
        when(path.get(anyString())).thenReturn(path);
        CriteriaBuilder cb = mock(CriteriaBuilder.class);
        CriteriaQuery<?> query = mock(CriteriaQuery.class);
        for (Specification<AuditLog> sp : cap.getAllValues()) sp.toPredicate(root, query, cb);
        verify(cb, times(3)).equal(any(), any(Object.class));
        verify(cb).greaterThanOrEqualTo(any(), any(LocalDateTime.class));
        verify(cb).lessThanOrEqualTo(any(), any(LocalDateTime.class));
    }
}
