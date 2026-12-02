package com.example.graduationprocessbe.controller;

import com.example.graduationprocessbe.dto.ApiResponseWrapper;
import com.example.graduationprocessbe.entity.User;
import com.example.graduationprocessbe.service.CurrentUserService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import org.springframework.jdbc.core.JdbcTemplate;

import java.text.Collator;
import java.util.*;

import static com.example.graduationprocessbe.util.ApiResponses.ok;

@RestController
@RequestMapping("/api/lecturer-directory")
@RequiredArgsConstructor
public class LecturerDirectoryController {
    private static final String READ = "hasAnyAuthority('VIEW_DS_GIANG_VIEN','VIEW_HO_SO_GIANG_VIEN')";
    private static final String WRITE = "hasAuthority('VIEW_HO_SO_GIANG_VIEN')";
    private static final int MAX_TAGS = 10;

    private final JdbcTemplate jdbc;
    private final CurrentUserService currentUser;

    public record TopicInput(String lecturerId, String title, String description, String requirements, Integer maxStudents, Boolean featured) {}
    public record ExpertiseInput(List<String> tags) {}

    @GetMapping
    @PreAuthorize(READ)
    public ResponseEntity<ApiResponseWrapper<List<Map<String, Object>>>> list(@RequestParam(defaultValue = "false") boolean includeEmpty) {
        List<Map<String, Object>> lecturers = new ArrayList<>();
        Map<String, Map<String, Object>> byId = new HashMap<>();
        jdbc.query("""
                SELECT u.id, u.username, u.full_name, u.email, p.photo_url
                FROM users u
                LEFT JOIN lecturer_profiles p ON p.user_id = u.id
                WHERE u.user_type = 'LECTURER' AND u.status = 'ACTIVE'
                  AND (? OR p.user_id IS NOT NULL OR EXISTS (SELECT 1 FROM lecturer_topics t WHERE t.lecturer_id = u.id))""",
                rs -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", rs.getString("id")); m.put("username", rs.getString("username"));
                    m.put("fullName", rs.getString("full_name")); m.put("email", rs.getString("email"));
                    m.put("photoUrl", rs.getString("photo_url"));
                    m.put("expertise", new ArrayList<String>()); m.put("topics", new ArrayList<Map<String, Object>>());
                    byId.put(rs.getString("id"), m); lecturers.add(m);
                }, includeEmpty);
        jdbc.query("SELECT user_id, tag FROM lecturer_expertise ORDER BY sort_order, tag", rs -> {
            Map<String, Object> m = byId.get(rs.getString("user_id"));
            if (m != null) { @SuppressWarnings("unchecked") List<String> l = (List<String>) m.get("expertise"); l.add(rs.getString("tag")); }
        });
        jdbc.query("SELECT id, lecturer_id, title, description, requirements, max_students, featured FROM lecturer_topics ORDER BY created_date DESC, sort_order", rs -> {
            Map<String, Object> m = byId.get(rs.getString("lecturer_id"));
            if (m == null) return;
            Map<String, Object> t = new LinkedHashMap<>();
            t.put("id", rs.getString("id")); t.put("title", rs.getString("title"));
            t.put("description", rs.getString("description"));
            t.put("requirements", rs.getString("requirements")); t.put("maxStudents", rs.getInt("max_students"));
            t.put("featured", rs.getBoolean("featured"));
            @SuppressWarnings("unchecked") List<Map<String, Object>> l = (List<Map<String, Object>>) m.get("topics"); l.add(t);
        });
        Collator collator = Collator.getInstance(Locale.forLanguageTag("vi"));
        lecturers.sort(Comparator.comparing((Map<String, Object> m) -> givenName((String) m.get("fullName")), collator)
                .thenComparing(m -> (String) m.get("fullName"), collator));
        return ok(lecturers);
    }

    @PostMapping("/topics")
    @PreAuthorize(WRITE)
    @Transactional
    public ResponseEntity<ApiResponseWrapper<String>> create(@RequestBody TopicInput in, Authentication auth) {
        User me = me();
        String lecturerId = in.lecturerId() == null || in.lecturerId().isBlank() ? me.getId() : in.lecturerId();
        requireOwnerOrStaff(lecturerId, me, auth);
        requireLecturer(lecturerId);
        Validated v = validate(in);
        String id = UUID.randomUUID().toString();
        Integer next = jdbc.queryForObject("SELECT COALESCE(MAX(sort_order),-1)+1 FROM lecturer_topics WHERE lecturer_id=?", Integer.class, lecturerId);
        jdbc.update("""
                INSERT INTO lecturer_topics(id, lecturer_id, title, description, requirements, max_students, featured, sort_order, created_by, last_modified_by)
                VALUES (?,?,?,?,?,?,?,?,?,?)""", id, lecturerId, v.title, v.description, v.requirements, v.max, v.featured, next, me.getId(), me.getId());
        jdbc.update("INSERT INTO lecturer_profiles(user_id) VALUES (?) ON CONFLICT (user_id) DO NOTHING", lecturerId);
        return ok(id);
    }

    @PutMapping("/topics/{id}")
    @PreAuthorize(WRITE)
    @Transactional
    public ResponseEntity<ApiResponseWrapper<Void>> update(@PathVariable String id, @RequestBody TopicInput in, Authentication auth) {
        User me = me();
        requireOwnerOrStaff(topicOwner(id), me, auth);
        Validated v = validate(in);
        jdbc.update("""
                UPDATE lecturer_topics SET title=?, description=?, requirements=?, max_students=?, featured=?, last_modified_by=?, last_modified_date=now()
                WHERE id=?""", v.title, v.description, v.requirements, v.max, v.featured, me.getId(), id);
        return ok(null);
    }

    @DeleteMapping("/topics/{id}")
    @PreAuthorize(WRITE)
    @Transactional
    public ResponseEntity<ApiResponseWrapper<Void>> delete(@PathVariable String id, Authentication auth) {
        requireOwnerOrStaff(topicOwner(id), me(), auth);
        jdbc.update("DELETE FROM lecturer_topics WHERE id=?", id);
        return ok(null);
    }

    @PutMapping("/{lecturerId}/expertise")
    @PreAuthorize(WRITE)
    @Transactional
    public ResponseEntity<ApiResponseWrapper<Void>> expertise(@PathVariable String lecturerId, @RequestBody ExpertiseInput in, Authentication auth) {
        requireOwnerOrStaff(lecturerId, me(), auth);
        requireLecturer(lecturerId);
        LinkedHashSet<String> tags = new LinkedHashSet<>();
        for (String t : in.tags() == null ? List.<String>of() : in.tags()) {
            String s = t == null ? "" : t.trim();
            if (s.isEmpty()) continue;
            if (s.length() > 100) throw new IllegalArgumentException("Mỗi thẻ chuyên môn tối đa 100 ký tự");
            tags.add(s);
        }
        if (tags.size() > MAX_TAGS) throw new IllegalArgumentException("Tối đa " + MAX_TAGS + " thẻ chuyên môn");
        jdbc.update("INSERT INTO lecturer_profiles(user_id) VALUES (?) ON CONFLICT (user_id) DO NOTHING", lecturerId);
        jdbc.update("DELETE FROM lecturer_expertise WHERE user_id=?", lecturerId);
        int order = 0;
        for (String tag : tags) jdbc.update("INSERT INTO lecturer_expertise(user_id, tag, sort_order) VALUES (?,?,?)", lecturerId, tag, order++);
        return ok(null);
    }

    private record Validated(String title, String description, String requirements, int max, boolean featured) {}

    private Validated validate(TopicInput in) {
        String title = in.title() == null ? "" : in.title().trim();
        String desc = in.description() == null ? "" : in.description().trim();
        String req = in.requirements() == null ? "" : in.requirements().trim();
        int max = in.maxStudents() == null ? 1 : in.maxStudents();
        if (title.isEmpty()) throw new IllegalArgumentException("Tên đề tài không được để trống");
        if (title.length() > 2000) throw new IllegalArgumentException("Tên đề tài tối đa 2000 ký tự");
        if (desc.length() > 20000) throw new IllegalArgumentException("Nội dung đề tài quá dài");
        if (req.length() > 4000) throw new IllegalArgumentException("Yêu cầu tối đa 4000 ký tự");
        if (max < 1 || max > 2) throw new IllegalArgumentException("Số sinh viên tối đa chỉ được là 1 hoặc 2");
        return new Validated(title, desc, req, max, Boolean.TRUE.equals(in.featured()));
    }

    private User me() {
        return currentUser.getCurrentUser().orElseThrow(() -> new AccessDeniedException("Chưa đăng nhập"));
    }

    private String topicOwner(String id) {
        List<String> r = jdbc.queryForList("SELECT lecturer_id FROM lecturer_topics WHERE id=?", String.class, id);
        if (r.isEmpty()) throw new IllegalArgumentException("Không tìm thấy đề tài");
        return r.get(0);
    }

    private void requireLecturer(String id) {
        Integer n = jdbc.queryForObject("SELECT count(*) FROM users WHERE id=? AND user_type='LECTURER' AND status='ACTIVE'", Integer.class, id);
        if (n == null || n == 0) throw new IllegalArgumentException("Giảng viên không tồn tại hoặc không hoạt động");
    }

    private void requireOwnerOrStaff(String ownerId, User me, Authentication auth) {
        boolean staff = auth.getAuthorities().stream().anyMatch(a ->
                a.getAuthority().equals("ROLE_ADMIN") || a.getAuthority().equals("ROLE_FACULTY_STAFF"));
        if (!staff && !Objects.equals(ownerId, me.getId()))
            throw new AccessDeniedException("Chỉ giảng viên sở hữu hoặc văn phòng khoa mới được chỉnh sửa");
    }

    private static String givenName(String fullName) {
        String s = fullName == null ? "" : fullName.trim();
        int i = s.lastIndexOf(' ');
        return i < 0 ? s : s.substring(i + 1);
    }
}
