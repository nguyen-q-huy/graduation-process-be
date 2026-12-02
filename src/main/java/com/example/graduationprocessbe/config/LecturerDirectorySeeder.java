package com.example.graduationprocessbe.config;

import com.example.graduationprocessbe.entity.Role;
import com.example.graduationprocessbe.entity.User;
import com.example.graduationprocessbe.entity.UserRole;
import com.example.graduationprocessbe.repository.RoleRepository;
import com.example.graduationprocessbe.repository.UserRepository;
import com.example.graduationprocessbe.repository.UserRoleRepository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;

/** Creates the lecturer directory tables and seeds lecturer accounts, expertise and suggested topics once. */
@Slf4j
@Component
@RequiredArgsConstructor
public class LecturerDirectorySeeder {
    // v2 replaces the topics seeded by v1 with the faculty's spreadsheet (title, description, requirements, capacity).
    private static final String MARKER = "lecturer-directory-v2";

    private final JdbcTemplate jdbc;
    private final UserRepository userRepository;
    private final RoleRepository roleRepository;
    private final UserRoleRepository userRoleRepository;
    private final PasswordEncoder passwordEncoder;
    private final ObjectMapper objectMapper;

    @Value("${app.lecturer-seed.password:admin123}")
    private String seedPassword;

    @Transactional
    public void apply() throws Exception {
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS lecturer_profiles (
                  user_id VARCHAR(36) PRIMARY KEY REFERENCES users(id) ON DELETE CASCADE,
                  photo_url VARCHAR(500))""");
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS lecturer_expertise (
                  user_id VARCHAR(36) NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                  tag VARCHAR(100) NOT NULL,
                  sort_order INT NOT NULL DEFAULT 0,
                  PRIMARY KEY (user_id, tag))""");
        jdbc.execute("""
                CREATE TABLE IF NOT EXISTS lecturer_topics (
                  id VARCHAR(36) PRIMARY KEY,
                  lecturer_id VARCHAR(36) NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                  title VARCHAR(2000) NOT NULL,
                  requirements VARCHAR(4000) NOT NULL DEFAULT '',
                  max_students INT NOT NULL DEFAULT 1,
                  sort_order INT NOT NULL DEFAULT 0,
                  created_by VARCHAR(36),
                  created_date TIMESTAMP NOT NULL DEFAULT now(),
                  last_modified_by VARCHAR(36),
                  last_modified_date TIMESTAMP NOT NULL DEFAULT now())""");
        jdbc.execute("CREATE INDEX IF NOT EXISTS idx_lecturer_topics_lecturer ON lecturer_topics(lecturer_id)");
        jdbc.execute("ALTER TABLE lecturer_topics ADD COLUMN IF NOT EXISTS description TEXT NOT NULL DEFAULT ''");
        jdbc.execute("ALTER TABLE lecturer_topics ALTER COLUMN description TYPE TEXT");
        jdbc.execute("ALTER TABLE lecturer_topics ADD COLUMN IF NOT EXISTS featured BOOLEAN NOT NULL DEFAULT FALSE");

        jdbc.update("""
                UPDATE menus SET label='Đề tài gợi ý', last_modified_date=now() WHERE code='ho-so-giang-vien'
                  AND NOT EXISTS (SELECT 1 FROM app_seed_versions WHERE version='lecturer-topics-menu-label-v1')""");
        jdbc.update("""
                UPDATE permissions SET name='Truy cập / Xem: Đề tài gợi ý' WHERE code='VIEW_HO_SO_GIANG_VIEN'
                  AND NOT EXISTS (SELECT 1 FROM app_seed_versions WHERE version='lecturer-topics-menu-label-v1')""");
        jdbc.update("INSERT INTO app_seed_versions(version) VALUES ('lecturer-topics-menu-label-v1') ON CONFLICT DO NOTHING");

        String faculty = "faculty-menu-restructure-v1";
        if (Boolean.FALSE.equals(jdbc.queryForObject(
                "SELECT EXISTS(SELECT 1 FROM app_seed_versions WHERE version=?)", Boolean.class, faculty))) {
            jdbc.update("UPDATE menus SET label='Quản lý đồ án', last_modified_date=now() WHERE code='ho-so-tien-do'");
            jdbc.update("UPDATE permissions SET name='Truy cập / Xem: Quản lý đồ án' WHERE menu_code='ho-so-tien-do' AND name LIKE '%Hồ sơ & duyệt%'");
            jdbc.update("UPDATE menus SET parent_id=(SELECT id FROM menus WHERE code='ho-so-tien-do'), sort_order=94, last_modified_date=now() WHERE code='theo-doi-tre-han'");
            jdbc.update("UPDATE menus SET parent_id=(SELECT id FROM menus WHERE code='thong-tin-chung'), sort_order=14, last_modified_date=now() WHERE code='bao-cao-tien-do'");
            jdbc.update("UPDATE menus SET active=false, last_modified_date=now() WHERE code='bao-cao-thong-ke'");
            jdbc.update("INSERT INTO app_seed_versions(version) VALUES (?)", faculty);
        }

        jdbc.update("""
                UPDATE lecturer_topics SET max_students = CASE WHEN max_students >= 2 THEN 2 ELSE 1 END
                WHERE max_students NOT IN (1,2)
                  AND NOT EXISTS (SELECT 1 FROM app_seed_versions WHERE version='lecturer-topics-max-2-v1')""");
        jdbc.update("INSERT INTO app_seed_versions(version) VALUES ('lecturer-topics-max-2-v1') ON CONFLICT DO NOTHING");

        Integer done = jdbc.queryForObject("SELECT count(*) FROM app_seed_versions WHERE version=?", Integer.class, MARKER);
        if (done != null && done > 0) return;

        JsonNode data = objectMapper.readTree(new ClassPathResource("lecturer-directory.json").getInputStream());
        Role lecturerRole = roleRepository.findByRoleCode("LECTURER").orElseThrow();
        String hash = passwordEncoder.encode(seedPassword);
        int created = 0;
        for (JsonNode item : data) {
            String username = item.get("username").asText();
            String email = item.get("email").asText();
            Optional<User> existing = userRepository.findByUsername(username);
            String userId;
            if (existing.isPresent()) {
                userId = existing.get().getId();
            } else if (userRepository.existsByEmail(email)) {
                log.warn("Bỏ qua giảng viên {}: email đã thuộc tài khoản khác", email);
                continue;
            } else {
                User user = new User();
                user.setUsername(username); user.setEmail(email); user.setFullName(item.get("fullName").asText());
                user.setPasswordHash(hash); user.setUserType("LECTURER"); user.setStatus("ACTIVE");
                userId = userRepository.saveAndFlush(user).getId();
                created++;
            }
            if (!userRoleRepository.existsByUserIdAndRoleId(userId, lecturerRole.getId())) {
                UserRole ur = new UserRole();
                ur.setUserId(userId); ur.setRoleId(lecturerRole.getId()); ur.setThesisRoundId(null);
                userRoleRepository.save(ur);
            }
            String photo = item.hasNonNull("photo") ? item.get("photo").asText() : null;
            jdbc.update("INSERT INTO lecturer_profiles(user_id, photo_url) VALUES (?,?) ON CONFLICT (user_id) DO NOTHING", userId, photo);
            int order = 0;
            for (JsonNode tag : item.get("expertise")) {
                jdbc.update("INSERT INTO lecturer_expertise(user_id, tag, sort_order) VALUES (?,?,?) ON CONFLICT DO NOTHING",
                        userId, tag.asText(), order++);
            }
            jdbc.update("DELETE FROM lecturer_topics WHERE lecturer_id=?", userId);
            order = 0;
            for (JsonNode topic : item.get("topics")) {
                jdbc.update("""
                        INSERT INTO lecturer_topics(id, lecturer_id, title, description, requirements, max_students, sort_order, created_by, last_modified_by)
                        VALUES (?,?,?,?,?,?,?,?,?)""",
                        java.util.UUID.randomUUID().toString(), userId, topic.get("title").asText(),
                        topic.get("description").asText(), topic.get("requirements").asText(),
                        Math.max(1, topic.get("maxStudents").asInt(1)), order++, userId, userId);
            }
        }
        jdbc.update("INSERT INTO app_seed_versions(version) VALUES (?)", MARKER);
        log.info("Lecturer directory seeded: {} new lecturer accounts", created);
    }
}
