package com.example.graduationprocessbe.service.impl;

import com.example.graduationprocessbe.dto.PageResponse;
import com.example.graduationprocessbe.dto.request.UpdateThesisRequest;
import com.example.graduationprocessbe.dto.response.ActivityHistoryResponse;
import com.example.graduationprocessbe.dto.response.MemberResponse;
import com.example.graduationprocessbe.dto.response.ThesisResponse;
import com.example.graduationprocessbe.dto.response.UserResponse;
import com.example.graduationprocessbe.entity.Member;
import com.example.graduationprocessbe.entity.MemberId;
import com.example.graduationprocessbe.entity.Thesis;
import com.example.graduationprocessbe.entity.User;
import com.example.graduationprocessbe.exception.ApplicationException;
import com.example.graduationprocessbe.exception.ResourceNotFoundException;
import com.example.graduationprocessbe.mapper.ThesisMapper;
import com.example.graduationprocessbe.mapper.UserMapper;
import com.example.graduationprocessbe.repository.MemberRepository;
import com.example.graduationprocessbe.repository.ThesisRepository;
import com.example.graduationprocessbe.repository.UserRepository;
import com.example.graduationprocessbe.service.CurrentUserService;
import com.example.graduationprocessbe.service.PermissionGuard;
import com.example.graduationprocessbe.service.WorkflowPresentationService;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Path;
import jakarta.persistence.criteria.Root;
import org.flowable.engine.HistoryService;
import org.flowable.engine.RuntimeService;
import org.flowable.engine.TaskService;
import org.flowable.engine.history.HistoricActivityInstance;
import org.flowable.task.api.Task;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;

import java.util.Date;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("ThesisServiceImpl")
class ThesisServiceImplTest {
    @Mock ThesisRepository thesisRepository;
    @Mock UserRepository userRepository;
    @Mock MemberRepository memberRepository;
    @Mock ThesisMapper thesisMapper;
    @Mock UserMapper userMapper;
    @Mock RuntimeService runtimeService;
    @Mock TaskService taskService;
    @Mock HistoryService historyService;
    @Mock WorkflowPresentationService presentation;
    @Mock PermissionGuard permissionGuard;
    @Mock CurrentUserService currentUser;
    @Mock JdbcTemplate jdbc;

    ThesisServiceImpl service;

    @BeforeEach
    void init() {
        service = new ThesisServiceImpl(thesisRepository, userRepository, memberRepository, thesisMapper, userMapper,
            runtimeService, taskService, historyService, presentation, permissionGuard, currentUser, jdbc);
        when(thesisMapper.toResponse(any(Thesis.class))).thenReturn(new ThesisResponse());
        when(presentation.describe(any(), any())).thenAnswer(i -> i.getArgument(1));
        when(thesisRepository.save(any(Thesis.class))).thenAnswer(i -> i.getArgument(0));
    }

    User user(String id, String type) {
        User u = new User();
        u.setId(id);
        u.setUserType(type);
        u.setEmail(id + "@x.com");
        return u;
    }

    Thesis thesis(String pi, String status) {
        Thesis t = new Thesis();
        t.setId("t1");
        t.setTitle("Old");
        t.setPhaseId("ph1");
        t.setStudent(user("leader", "STUDENT"));
        t.setLecturer(user("lect", "LECTURER"));
        t.setProcessInstanceId(pi);
        t.setCurrentStatus(status);
        return t;
    }

    void found(Thesis t) {
        when(thesisRepository.findById("t1")).thenReturn(Optional.of(t));
    }

    void actor(User u) {
        when(currentUser.getCurrentUser()).thenReturn(Optional.of(u));
    }

    void facultyCount(Integer n) {
        when(jdbc.queryForObject(contains("user_roles"), eq(Integer.class), any(Object[].class))).thenReturn(n);
    }

    Member member(String userId, boolean locked) {
        Member m = new Member(userId, "t1");
        m.setLocked(locked);
        return m;
    }

    @Nested
    @DisplayName("search")
    class Search {
        @Test
        @DisplayName("Tìm kiếm với mọi bộ lọc và thực thi Specification")
        void allFilters() {
            when(thesisRepository.findAll(any(Specification.class), any(Pageable.class)))
                .thenReturn(new PageImpl<>(List.of(thesis(null, null))));
            when(memberRepository.findByUserId("s1")).thenReturn(List.of(member("s1", false)));
            when(jdbc.queryForList(anyString(), eq(String.class), any(Object[].class))).thenReturn(List.of("t1"));

            PageResponse<ThesisResponse> r1 = service.search("a%b", "s1", "l1", "x, y", "EXECUTION", "ph1", 1, 10, "title", "asc");
            PageResponse<ThesisResponse> r2 = service.search(null, null, null, "!x,y", "APPROVAL", null, 1, 10, null, null);
            when(jdbc.queryForList(anyString(), eq(String.class), any(Object[].class))).thenReturn(List.of());
            PageResponse<ThesisResponse> r3 = service.search(" ", " ", " ", " ", "OTHER", " ", 1, 10, "bad", "desc");
            PageResponse<ThesisResponse> r4 = service.search(null, null, null, null, "EXECUTION", null, 1, 10, null, null);

            assertEquals(1, r1.getContent().size());
            assertEquals(1, r2.getContent().size());
            assertEquals(1, r3.getContent().size());
            assertEquals(1, r4.getContent().size());

            ArgumentCaptor<Specification<Thesis>> cap = ArgumentCaptor.forClass(Specification.class);
            verify(thesisRepository, times(4)).findAll(cap.capture(), any(Pageable.class));
            Root<Thesis> root = mock(Root.class);
            Path<Object> path = mock(Path.class);
            when(root.get(anyString())).thenReturn(path);
            when(path.get(anyString())).thenReturn(path);
            CriteriaBuilder cb = mock(CriteriaBuilder.class);
            CriteriaQuery<?> query = mock(CriteriaQuery.class);
            for (Specification<Thesis> s : cap.getAllValues()) s.toPredicate(root, query, cb);
            verify(cb, atLeastOnce()).not(any());
            verify(cb, atLeastOnce()).disjunction();
            verify(cb, atLeastOnce()).like(any(), anyString(), eq('\\'));
        }
    }

    @Nested
    @DisplayName("update")
    class Update {
        @Test
        @DisplayName("Không tìm thấy hồ sơ")
        void notFound() {
            when(thesisRepository.findById("t1")).thenReturn(Optional.empty());
            assertThrows(ResourceNotFoundException.class, () -> service.update("t1", new UpdateThesisRequest()));
        }

        @Test
        @DisplayName("Không thuộc phạm vi quản lý (không phải ADMIN/Khoa)")
        void denied() {
            found(thesis(null, null));
            actor(user("x", "LECTURER"));
            facultyCount(0);
            assertThrows(AccessDeniedException.class, () -> service.update("t1", new UpdateThesisRequest()));
            facultyCount(null);
            assertThrows(AccessDeniedException.class, () -> service.update("t1", new UpdateThesisRequest()));
        }

        @Test
        @DisplayName("Khoa cập nhật mọi trường khi chưa có quy trình")
        void updateAll() {
            Thesis t = thesis(null, null);
            found(t);
            actor(user("f", "LECTURER"));
            facultyCount(1);
            User newLecturer = user("l2", "LECTURER");
            when(userRepository.findById("l2")).thenReturn(Optional.of(newLecturer));
            UpdateThesisRequest r = new UpdateThesisRequest();
            r.setTitle("New");
            r.setTitleEn("  En ");
            r.setDescription("D");
            r.setPhaseId("ph1");
            r.setLecturerId("l2");

            service.update("t1", r);

            assertEquals("New", t.getTitle());
            assertEquals("En", t.getTitleEn());
            assertEquals("D", t.getDescription());
            assertSame(newLecturer, t.getLecturer());
            r.setTitleEn(" ");
            service.update("t1", r);
            assertNull(t.getTitleEn());
        }

        @Test
        @DisplayName("ADMIN cập nhật trống và GVHD không tồn tại")
        void adminEdge() {
            Thesis t = thesis(null, null);
            found(t);
            actor(user("a", "ADMIN"));
            service.update("t1", new UpdateThesisRequest());
            assertEquals("Old", t.getTitle());
            UpdateThesisRequest r = new UpdateThesisRequest();
            r.setLecturerId("zz");
            when(userRepository.findById("zz")).thenReturn(Optional.empty());
            assertThrows(ResourceNotFoundException.class, () -> service.update("t1", r));
        }

        @Test
        @DisplayName("Đổi đợt bị từ chối")
        void phaseChange() {
            found(thesis(null, null));
            actor(user("a", "ADMIN"));
            UpdateThesisRequest r = new UpdateThesisRequest();
            r.setPhaseId("other");
            assertThrows(IllegalArgumentException.class, () -> service.update("t1", r));
        }

        @Test
        @DisplayName("Đề cương đã duyệt không được sửa tiêu đề/mô tả nhưng sửa trong bước đề xuất thì được")
        void approvedProposal() {
            Thesis approved = thesis("pi", "doThesis");
            found(approved);
            actor(user("a", "ADMIN"));
            UpdateThesisRequest title = new UpdateThesisRequest();
            title.setTitle("Changed");
            assertThrows(IllegalArgumentException.class, () -> service.update("t1", title));
            UpdateThesisRequest en = new UpdateThesisRequest();
            en.setTitleEn("x");
            assertThrows(IllegalArgumentException.class, () -> service.update("t1", en));
            UpdateThesisRequest sameTitle = new UpdateThesisRequest();
            sameTitle.setTitle("Old");
            assertDoesNotThrow(() -> service.update("t1", sameTitle));

            Thesis proposal = thesis("pi", "reviewProposal");
            found(proposal);
            service.update("t1", title);
            assertEquals("Changed", proposal.getTitle());
        }

        @Test
        @DisplayName("Đổi GVHD sau khi quy trình bắt đầu bị từ chối, cùng GVHD thì được")
        void lecturerLocked() {
            Thesis t = thesis("pi", "reviewProposal");
            found(t);
            actor(user("a", "ADMIN"));
            when(userRepository.findById("lect")).thenReturn(Optional.of(t.getLecturer()));
            UpdateThesisRequest r = new UpdateThesisRequest();
            r.setLecturerId("other");
            assertThrows(IllegalArgumentException.class, () -> service.update("t1", r));
            r.setLecturerId("lect");
            assertDoesNotThrow(() -> service.update("t1", r));
        }
    }

    @Nested
    @DisplayName("delete")
    class Delete {
        @Test
        @DisplayName("Xóa hồ sơ có quy trình đang chạy")
        void withProcess() {
            Thesis t = thesis("pi", "x");
            found(t);
            actor(user("a", "ADMIN"));
            var query = mock(org.flowable.engine.runtime.ProcessInstanceQuery.class);
            when(runtimeService.createProcessInstanceQuery()).thenReturn(query);
            when(query.processInstanceId("pi")).thenReturn(query);
            when(query.count()).thenReturn(1L);
            service.delete("t1");
            verify(runtimeService).deleteProcessInstance("pi", "Thesis deleted");
            verify(memberRepository).deleteByThesisId("t1");
            verify(thesisRepository).delete(t);
        }

        @Test
        @DisplayName("Xóa hồ sơ quy trình đã kết thúc hoặc chưa có quy trình")
        void withoutProcess() {
            Thesis t = thesis("pi", "x");
            found(t);
            actor(user("a", "ADMIN"));
            var query = mock(org.flowable.engine.runtime.ProcessInstanceQuery.class);
            when(runtimeService.createProcessInstanceQuery()).thenReturn(query);
            when(query.processInstanceId("pi")).thenReturn(query);
            when(query.count()).thenReturn(0L);
            service.delete("t1");
            verify(runtimeService, never()).deleteProcessInstance(any(), any());
            Thesis t2 = thesis(null, null);
            found(t2);
            service.delete("t1");
            verify(thesisRepository, times(2)).delete(t2);
        }
    }

    @Nested
    @DisplayName("Thành viên nhóm")
    class Members {
        @Test
        @DisplayName("getMembers ánh xạ người dùng, thiếu user thì null")
        void get() {
            found(thesis(null, null));
            when(memberRepository.findByThesisId("t1")).thenReturn(List.of(member("u1", true), member("u2", false)));
            UserResponse ur = new UserResponse();
            when(userRepository.findById("u1")).thenReturn(Optional.of(user("u1", "STUDENT")));
            when(userRepository.findById("u2")).thenReturn(Optional.empty());
            when(userMapper.toResponse(any(User.class))).thenReturn(ur);
            List<MemberResponse> out = service.getMembers("t1");
            assertSame(ur, out.get(0).getUser());
            assertTrue(out.get(0).isLocked());
            assertNull(out.get(1).getUser());
        }

        @Nested
        @DisplayName("addMember")
        class Add {
            Thesis t;

            @BeforeEach
            void s() {
                t = thesis(null, null);
                found(t);
                actor(ThesisServiceImplTest.this.user("a", "ADMIN"));
                when(userRepository.findById("s2")).thenReturn(Optional.of(ThesisServiceImplTest.this.user("s2", "STUDENT")));
            }

            @Test
            @DisplayName("Thành công")
            void ok() {
                service.addMember("t1", "s2");
                verify(memberRepository).save(argThat(m -> "ph1".equals(m.getThesisRoundId()) && "s2".equals(m.getUserId())));
            }

            @Test
            @DisplayName("Quy trình đã bắt đầu")
            void started() {
                t.setProcessInstanceId("pi");
                assertThrows(IllegalArgumentException.class, () -> service.addMember("t1", "s2"));
            }

            @Test
            @DisplayName("User không tồn tại / không phải sinh viên")
            void user() {
                assertThrows(ResourceNotFoundException.class, () -> service.addMember("t1", "none"));
                when(userRepository.findById("l")).thenReturn(Optional.of(ThesisServiceImplTest.this.user("l", "LECTURER")));
                assertThrows(IllegalArgumentException.class, () -> service.addMember("t1", "l"));
            }

            @Test
            @DisplayName("Nhóm đầy")
            void full() {
                when(memberRepository.findByThesisId("t1")).thenReturn(List.of(member("a", false), member("b", false)));
                assertThrows(IllegalArgumentException.class, () -> service.addMember("t1", "s2"));
            }

            @Test
            @DisplayName("Đã thuộc nhóm khác trong đợt")
            void otherGroup() {
                Member m = member("s2", false);
                m.setThesisRoundId("ph1");
                when(memberRepository.findByUserId("s2")).thenReturn(List.of(m));
                assertThrows(IllegalArgumentException.class, () -> service.addMember("t1", "s2"));
            }

            @Test
            @DisplayName("Đã tồn tại")
            void exists() {
                when(memberRepository.existsById(new MemberId("s2", "t1"))).thenReturn(true);
                assertThrows(ApplicationException.class, () -> service.addMember("t1", "s2"));
            }
        }

        @Nested
        @DisplayName("removeMember")
        class Remove {
            @Test
            @DisplayName("Thành công")
            void ok() {
                found(thesis(null, null));
                actor(user("a", "ADMIN"));
                when(memberRepository.existsById(new MemberId("s2", "t1"))).thenReturn(true);
                service.removeMember("t1", "s2");
                verify(memberRepository).deleteById(new MemberId("s2", "t1"));
            }

            @Test
            @DisplayName("Các lỗi: đã bắt đầu, trưởng nhóm, không phải thành viên")
            void errors() {
                Thesis t = thesis("pi", null);
                found(t);
                actor(user("a", "ADMIN"));
                assertThrows(IllegalArgumentException.class, () -> service.removeMember("t1", "s2"));
                t.setProcessInstanceId(null);
                assertThrows(IllegalArgumentException.class, () -> service.removeMember("t1", "leader"));
                assertThrows(ResourceNotFoundException.class, () -> service.removeMember("t1", "s2"));
            }
        }

        @Nested
        @DisplayName("setMemberLocked")
        class Lock {
            @Test
            @DisplayName("Chưa đăng nhập / không phải trưởng nhóm / khóa trưởng nhóm / không là thành viên")
            void errors() {
                found(thesis(null, null));
                when(currentUser.getCurrentUser()).thenReturn(Optional.empty());
                assertThrows(AccessDeniedException.class, () -> service.setMemberLocked("t1", "s2", true));
                actor(user("other", "STUDENT"));
                assertThrows(AccessDeniedException.class, () -> service.setMemberLocked("t1", "s2", true));
                actor(user("leader", "STUDENT"));
                assertThrows(IllegalArgumentException.class, () -> service.setMemberLocked("t1", "leader", true));
                assertThrows(ResourceNotFoundException.class, () -> service.setMemberLocked("t1", "s2", true));
            }

            @Test
            @DisplayName("Khóa thành viên và chuyển task cho trưởng nhóm")
            void lockWithTasks() {
                found(thesis("pi", null));
                actor(user("leader", "STUDENT"));
                Member m = member("s2", false);
                when(memberRepository.findById(new MemberId("s2", "t1"))).thenReturn(Optional.of(m));
                Task task = mock(Task.class);
                when(task.getId()).thenReturn("task1");
                var tq = mock(org.flowable.task.api.TaskQuery.class, RETURNS_SELF);
                when(taskService.createTaskQuery()).thenReturn(tq);
                when(tq.list()).thenReturn(List.of(task));
                service.setMemberLocked("t1", "s2", true);
                assertTrue(m.isLocked());
                verify(taskService).setAssignee("task1", "leader");
            }

            @Test
            @DisplayName("Mở khóa bởi ADMIN, không đụng đến task")
            void unlock() {
                found(thesis("pi", null));
                actor(user("a", "ADMIN"));
                Member m = member("s2", true);
                when(memberRepository.findById(new MemberId("s2", "t1"))).thenReturn(Optional.of(m));
                service.setMemberLocked("t1", "s2", false);
                assertFalse(m.isLocked());
                verify(taskService, never()).createTaskQuery();
            }

            @Test
            @DisplayName("Khóa khi chưa có quy trình")
            void lockNoProcess() {
                found(thesis(null, null));
                actor(user("leader", "STUDENT"));
                when(memberRepository.findById(new MemberId("s2", "t1"))).thenReturn(Optional.of(member("s2", false)));
                service.setMemberLocked("t1", "s2", true);
                verify(taskService, never()).createTaskQuery();
            }
        }

        @Nested
        @DisplayName("changeLeader")
        class Leader {
            @Test
            @DisplayName("Chưa đăng nhập")
            void anonymous() {
                found(thesis(null, null));
                when(currentUser.getCurrentUser()).thenReturn(Optional.empty());
                assertThrows(AccessDeniedException.class, () -> service.changeLeader("t1", "s2"));
            }

            @Test
            @DisplayName("Không có quyền (không ADMIN, GVHD, Khoa)")
            void denied() {
                found(thesis(null, null));
                actor(user("x", "STUDENT"));
                facultyCount(0);
                assertThrows(AccessDeniedException.class, () -> service.changeLeader("t1", "s2"));
                facultyCount(null);
                assertThrows(AccessDeniedException.class, () -> service.changeLeader("t1", "s2"));
            }

            @Test
            @DisplayName("Đã là trưởng nhóm / không phải thành viên / user không tồn tại")
            void errors() {
                found(thesis(null, null));
                actor(user("lect", "LECTURER"));
                facultyCount(0);
                assertThrows(IllegalArgumentException.class, () -> service.changeLeader("t1", "leader"));
                assertThrows(IllegalArgumentException.class, () -> service.changeLeader("t1", "s2"));
                when(memberRepository.findById(new MemberId("s2", "t1"))).thenReturn(Optional.of(member("s2", true)));
                assertThrows(ResourceNotFoundException.class, () -> service.changeLeader("t1", "s2"));
            }

            @Test
            @DisplayName("Đổi trưởng nhóm, cập nhật biến quy trình")
            void ok() {
                Thesis t = thesis("pi", null);
                found(t);
                actor(user("a", "ADMIN"));
                facultyCount(1);
                Member m = member("s2", true);
                when(memberRepository.findById(new MemberId("s2", "t1"))).thenReturn(Optional.of(m));
                User s2 = user("s2", "STUDENT");
                when(userRepository.findById("s2")).thenReturn(Optional.of(s2));
                service.changeLeader("t1", "s2");
                assertSame(s2, t.getStudent());
                assertFalse(m.isLocked());
                verify(runtimeService).setVariable("pi", "studentEmail", "s2@x.com");
            }

            @Test
            @DisplayName("Khoa đổi trưởng nhóm khi chưa có quy trình")
            void facultyNoProcess() {
                Thesis t = thesis(null, null);
                found(t);
                actor(user("f", "LECTURER"));
                facultyCount(1);
                when(memberRepository.findById(new MemberId("s2", "t1"))).thenReturn(Optional.of(member("s2", false)));
                when(userRepository.findById("s2")).thenReturn(Optional.of(user("s2", "STUDENT")));
                service.changeLeader("t1", "s2");
                verify(runtimeService, never()).setVariable(any(), any(), any());
            }
        }
    }

    @Nested
    @DisplayName("getHistory")
    class History {
        @Test
        @DisplayName("Chưa có quy trình thì rỗng")
        void empty() {
            found(thesis(null, null));
            assertTrue(service.getHistory("t1").isEmpty());
        }

        @Test
        @DisplayName("Bỏ sequenceFlow và ánh xạ thời gian")
        void ok() {
            found(thesis("pi", null));
            var q = mock(org.flowable.engine.history.HistoricActivityInstanceQuery.class, RETURNS_SELF);
            when(historyService.createHistoricActivityInstanceQuery()).thenReturn(q);
            HistoricActivityInstance task = mock(HistoricActivityInstance.class);
            when(task.getActivityId()).thenReturn("a1");
            when(task.getActivityType()).thenReturn("userTask");
            when(task.getStartTime()).thenReturn(new Date());
            when(task.getEndTime()).thenReturn(null);
            HistoricActivityInstance flow = mock(HistoricActivityInstance.class);
            when(flow.getActivityType()).thenReturn("sequenceFlow");
            when(q.list()).thenReturn(List.of(task, flow));
            List<ActivityHistoryResponse> out = service.getHistory("t1");
            assertEquals(1, out.size());
            assertNotNull(out.getFirst().getStartTime());
            assertNull(out.getFirst().getEndTime());
        }

        @Test
        @DisplayName("Có thời gian kết thúc")
        void withEnd() {
            found(thesis("pi", null));
            var q = mock(org.flowable.engine.history.HistoricActivityInstanceQuery.class, RETURNS_SELF);
            when(historyService.createHistoricActivityInstanceQuery()).thenReturn(q);
            HistoricActivityInstance a = mock(HistoricActivityInstance.class);
            when(a.getActivityType()).thenReturn("userTask");
            when(a.getStartTime()).thenReturn(new Date());
            when(a.getEndTime()).thenReturn(new Date());
            when(q.list()).thenReturn(List.of(a));
            assertNotNull(service.getHistory("t1").getFirst().getEndTime());
        }
    }
}
