package com.example.graduationprocessbe.service;

import com.example.graduationprocessbe.entity.User;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Per-thesis message thread shared by students, the advisor and faculty staff.
 * Messages are append-only on purpose: they serve as a record in case of a dispute.
 */
@Service
@RequiredArgsConstructor
public class ThesisMessageService {
    private static final int MAX_LENGTH = 4000;
    private static final Map<String, String> AUDIENCE_LABEL = Map.of("STUDENT", "sinh viên", "LECTURER", "giảng viên", "FACULTY", "Khoa");
    private final JdbcTemplate jdbc;
    private final ThesisProcessService theses;
    private final AtomicBoolean ready = new AtomicBoolean();

    private void ensureTable() {
        if (!ready.compareAndSet(false, true)) return;
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS thesis_messages (
                  id VARCHAR(36) PRIMARY KEY,
                  thesis_id VARCHAR(36) NOT NULL REFERENCES theses(id) ON DELETE CASCADE,
                  author_id VARCHAR(36) NOT NULL,
                  author_name VARCHAR(255) NOT NULL,
                  author_role VARCHAR(20) NOT NULL,
                  body TEXT NOT NULL,
                  created_at TIMESTAMP NOT NULL DEFAULT now())""");
        jdbc.execute("CREATE INDEX IF NOT EXISTS idx_thesis_messages_thesis ON thesis_messages(thesis_id, created_at)");
        jdbc.execute("ALTER TABLE thesis_messages ADD COLUMN IF NOT EXISTS audience VARCHAR(20) NOT NULL DEFAULT 'ALL'");
    }

    @Transactional
    public List<Map<String, Object>> list(String thesisId, User me) {
        ensureTable();
        theses.getThesis(thesisId); // same access rule as reading the thesis
        return jdbc.queryForList("""
                SELECT id, author_id AS "authorId", author_name AS "authorName", author_role AS "authorRole", audience, body,
                       created_at AS "createdAt"
                FROM thesis_messages WHERE thesis_id=? ORDER BY created_at ASC, id ASC""", thesisId);
    }

    @Transactional
    public Map<String, Object> post(String thesisId, User me, String rawBody, String rawAudience, boolean faculty) {
        ensureTable();
        theses.getThesis(thesisId);
        String audience = rawAudience == null ? "ALL" : rawAudience.strip().toUpperCase();
        if (!Set.of("ALL", "STUDENT", "LECTURER", "FACULTY").contains(audience)) throw new IllegalArgumentException("Đối tượng nhận không hợp lệ");
        String body = rawBody == null ? "" : rawBody.strip();
        if (body.isEmpty()) throw new IllegalArgumentException("Nội dung tin nhắn không được để trống");
        if (body.length() > MAX_LENGTH) throw new IllegalArgumentException("Tin nhắn tối đa " + MAX_LENGTH + " ký tự");

        String lecturerId = jdbc.queryForList("SELECT lecturer_id FROM theses WHERE id=?", String.class, thesisId)
                .stream().findFirst().orElse(null);
        boolean member = Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM members WHERE thesis_id=? AND user_id=?)", Boolean.class, thesisId, me.getId()));
        String role = faculty ? "FACULTY" : me.getId().equals(lecturerId) ? "LECTURER" : member ? "STUDENT" : null;
        if (role == null) throw new AccessDeniedException("Bạn không thuộc đồ án này");

        String id = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO thesis_messages(id, thesis_id, author_id, author_name, author_role, audience, body) VALUES (?,?,?,?,?,?,?)",
                id, thesisId, me.getId(), me.getFullName() == null ? me.getUsername() : me.getFullName(), role, audience, body);

        String title = jdbc.queryForObject("SELECT title FROM theses WHERE id=?", String.class, thesisId);
        String preview = body.length() > 200 ? body.substring(0, 200) + "…" : body;
        // Everyone on the thesis can read the note, but only the addressed role is notified.
        Map<String, String> recipients = new LinkedHashMap<>();
        if (audience.equals("ALL") || audience.equals("STUDENT"))
            jdbc.queryForList("SELECT user_id FROM members WHERE thesis_id=?", String.class, thesisId)
                    .forEach(u -> recipients.put(u, "/student/progress?thesis=" + thesisId));
        if ((audience.equals("ALL") || audience.equals("LECTURER")) && lecturerId != null)
            recipients.put(lecturerId, "/lecturer/advising/documents?thesis=" + thesisId);
        if (audience.equals("ALL") || audience.equals("FACULTY"))
            jdbc.queryForList("""
                    SELECT DISTINCT ur.user_id FROM user_roles ur JOIN roles r ON r.id=ur.role_id
                    WHERE r.role_code='FACULTY_STAFF' AND (ur.thesis_round_id IS NULL
                      OR ur.thesis_round_id=(SELECT phase_id FROM theses WHERE id=?))""", String.class, thesisId)
                    .forEach(u -> recipients.put(u, "/progress/list?thesis=" + thesisId));
        recipients.remove(me.getId());
        String heading = audience.equals("ALL") ? "Ghi chú mới trong đồ án: " : "Ghi chú gửi " + AUDIENCE_LABEL.get(audience) + ": ";
        recipients.forEach((userId, link) -> jdbc.update("""
                INSERT INTO notifications(id, user_id, title, body, link, priority, category, ref_key)
                VALUES (?,?,?,?,?,?,'TASK',?) ON CONFLICT (user_id, ref_key) DO NOTHING""",
                UUID.randomUUID().toString(), userId, heading + title,
                me.getFullName() + ": " + preview, link, audience.equals("ALL") ? "NORMAL" : "HIGH", "message:" + id));
        return jdbc.queryForMap("""
                SELECT id, author_id AS "authorId", author_name AS "authorName", author_role AS "authorRole", audience, body,
                       created_at AS "createdAt" FROM thesis_messages WHERE id=?""", id);
    }
}
