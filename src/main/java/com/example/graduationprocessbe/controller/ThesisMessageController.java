package com.example.graduationprocessbe.controller;

import com.example.graduationprocessbe.dto.ApiResponseWrapper;
import com.example.graduationprocessbe.entity.User;
import com.example.graduationprocessbe.service.CurrentUserService;
import com.example.graduationprocessbe.service.ThesisMessageService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

import static com.example.graduationprocessbe.util.ApiResponses.ok;

@RestController
@RequestMapping("/api/theses/{id}/messages")
@RequiredArgsConstructor
public class ThesisMessageController {
    private final ThesisMessageService messages;
    private final CurrentUserService currentUser;

    public record MessageInput(String body, String audience) {}

    @GetMapping
    public ResponseEntity<ApiResponseWrapper<List<Map<String, Object>>>> list(@PathVariable String id) {
        return ok(messages.list(id, me()));
    }

    @PostMapping
    public ResponseEntity<ApiResponseWrapper<Map<String, Object>>> post(@PathVariable String id, @RequestBody MessageInput in, Authentication auth) {
        boolean faculty = auth.getAuthorities().stream().anyMatch(a ->
                a.getAuthority().equals("ROLE_ADMIN") || a.getAuthority().equals("ROLE_FACULTY_STAFF"));
        return ok(messages.post(id, me(), in.body(), in.audience(), faculty));
    }

    private User me() {
        return currentUser.getCurrentUser().orElseThrow(() -> new AccessDeniedException("Chưa đăng nhập"));
    }
}
