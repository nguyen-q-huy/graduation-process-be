package com.example.graduationprocessbe.service.impl;

import com.example.graduationprocessbe.dto.PageResponse;
import com.example.graduationprocessbe.dto.request.CreateDepartmentRequest;
import com.example.graduationprocessbe.dto.request.UpdateDepartmentRequest;
import com.example.graduationprocessbe.dto.response.DepartmentResponse;
import com.example.graduationprocessbe.dto.response.PermissionResponse;
import com.example.graduationprocessbe.entity.Department;
import com.example.graduationprocessbe.entity.Permission;
import com.example.graduationprocessbe.exception.ApplicationException;
import com.example.graduationprocessbe.exception.ResourceNotFoundException;
import com.example.graduationprocessbe.mapper.DepartmentMapper;
import com.example.graduationprocessbe.mapper.PermissionMapper;
import com.example.graduationprocessbe.repository.DepartmentRepository;
import com.example.graduationprocessbe.repository.PermissionRepository;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Root;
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
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PermissionAndDepartmentServiceImplTest {

    @Nested
    @DisplayName("PermissionServiceImpl")
    class PermissionTests {
        @Mock PermissionRepository repository;
        @Mock PermissionMapper mapper;
        @InjectMocks PermissionServiceImpl service;

        @Test
        @DisplayName("Lấy toàn bộ quyền và ánh xạ sang response")
        void getAll() {
            // Given
            List<Permission> entities = List.of(new Permission());
            List<PermissionResponse> responses = List.of(new PermissionResponse());
            when(repository.findAll()).thenReturn(entities);
            when(mapper.toResponseList(entities)).thenReturn(responses);
            // When / Then
            assertSame(responses, service.getAllPermissions());
        }
    }

    @Nested
    @DisplayName("DepartmentServiceImpl")
    class DepartmentTests {
        @Mock DepartmentRepository repository;
        @Mock DepartmentMapper mapper;
        @InjectMocks DepartmentServiceImpl service;

        Department dept(String code, String name) {
            Department d = new Department();
            d.setId("d1");
            d.setDeptCode(code);
            d.setDeptName(name);
            return d;
        }

        @Test
        @DisplayName("Tạo khoa thành công")
        void createOk() {
            CreateDepartmentRequest req = new CreateDepartmentRequest();
            req.setDeptCode("CNTT");
            req.setDeptName("Công nghệ thông tin");
            Department saved = dept("CNTT", "Công nghệ thông tin");
            DepartmentResponse resp = new DepartmentResponse();
            when(repository.existsByDeptCode("CNTT")).thenReturn(false);
            when(repository.save(any(Department.class))).thenReturn(saved);
            when(mapper.toResponse(saved)).thenReturn(resp);
            assertSame(resp, service.create(req));
        }

        @Test
        @DisplayName("Tạo khoa trùng mã thì lỗi")
        void createDuplicate() {
            CreateDepartmentRequest req = new CreateDepartmentRequest();
            req.setDeptCode("CNTT");
            when(repository.existsByDeptCode("CNTT")).thenReturn(true);
            assertThrows(ApplicationException.class, () -> service.create(req));
            verify(repository, never()).save(any());
        }

        @Test
        @DisplayName("getById tìm thấy và không tìm thấy")
        void getById() {
            Department d = dept("A", "B");
            DepartmentResponse resp = new DepartmentResponse();
            when(repository.findById("d1")).thenReturn(Optional.of(d));
            when(repository.findById("x")).thenReturn(Optional.empty());
            when(mapper.toResponse(d)).thenReturn(resp);
            assertSame(resp, service.getById("d1"));
            assertThrows(ResourceNotFoundException.class, () -> service.getById("x"));
        }

        @Test
        @DisplayName("Tìm kiếm không từ khóa và có từ khóa, thực thi Specification")
        void search() {
            Department d = dept("A", "B");
            Page<Department> page = new PageImpl<>(List.of(d));
            DepartmentResponse resp = new DepartmentResponse();
            when(repository.findAll(any(Specification.class), any(Pageable.class))).thenReturn(page);
            when(mapper.toResponse(d)).thenReturn(resp);

            PageResponse<DepartmentResponse> r1 = service.search(null, 1, 10, "deptName", "asc");
            PageResponse<DepartmentResponse> r2 = service.search("  a_b ", 1, 10, "bad", "desc");
            PageResponse<DepartmentResponse> r3 = service.search("   ", 1, 10, null, null);

            assertEquals(1, r1.getContent().size());
            assertEquals(1, r2.getTotalElements());
            assertEquals(1, r3.getContent().size());

            ArgumentCaptor<Specification<Department>> captor = ArgumentCaptor.forClass(Specification.class);
            verify(repository, times(3)).findAll(captor.capture(), any(Pageable.class));
            Root<Department> root = mock(Root.class);
            CriteriaQuery<?> query = mock(CriteriaQuery.class);
            CriteriaBuilder cb = mock(CriteriaBuilder.class);
            for (Specification<Department> s : captor.getAllValues()) {
                s.toPredicate(root, query, cb);
            }
            verify(cb, atLeastOnce()).conjunction();
            verify(cb, atLeastOnce()).or(any(), any());
        }

        @Test
        @DisplayName("Cập nhật mã và tên khoa")
        void updateAll() {
            Department d = dept("OLD", "Old");
            UpdateDepartmentRequest req = new UpdateDepartmentRequest();
            req.setDeptCode("NEW");
            req.setDeptName("New");
            when(repository.findById("d1")).thenReturn(Optional.of(d));
            when(repository.existsByDeptCode("NEW")).thenReturn(false);
            when(repository.save(d)).thenReturn(d);
            service.update("d1", req);
            assertEquals("NEW", d.getDeptCode());
            assertEquals("New", d.getDeptName());
        }

        @Test
        @DisplayName("Cập nhật trùng mã thì lỗi")
        void updateDuplicate() {
            Department d = dept("OLD", "Old");
            UpdateDepartmentRequest req = new UpdateDepartmentRequest();
            req.setDeptCode("NEW");
            when(repository.findById("d1")).thenReturn(Optional.of(d));
            when(repository.existsByDeptCode("NEW")).thenReturn(true);
            assertThrows(ApplicationException.class, () -> service.update("d1", req));
        }

        @Test
        @DisplayName("Cập nhật không đổi gì / cùng mã")
        void updateNoChange() {
            Department d = dept("OLD", "Old");
            when(repository.findById("d1")).thenReturn(Optional.of(d));
            when(repository.save(d)).thenReturn(d);
            service.update("d1", new UpdateDepartmentRequest());
            UpdateDepartmentRequest same = new UpdateDepartmentRequest();
            same.setDeptCode("OLD");
            service.update("d1", same);
            verify(repository, never()).existsByDeptCode(any());
            assertEquals("Old", d.getDeptName());
        }

        @Test
        @DisplayName("Xóa khoa gọi delete và flush")
        void delete() {
            Department d = dept("A", "B");
            when(repository.findById("d1")).thenReturn(Optional.of(d));
            service.delete("d1");
            verify(repository).delete(d);
            verify(repository).flush();
        }
    }
}
