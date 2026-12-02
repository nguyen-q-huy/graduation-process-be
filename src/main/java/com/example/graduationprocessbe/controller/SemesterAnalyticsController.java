package com.example.graduationprocessbe.controller;

import com.example.graduationprocessbe.dto.ApiResponseWrapper;
import com.example.graduationprocessbe.service.SemesterAnalyticsService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static com.example.graduationprocessbe.util.ApiResponses.ok;

/** Faculty-only semester analytics; authorization is enforced here, not in the client. */
@RestController
@RequestMapping("/api/faculty/analytics")
@RequiredArgsConstructor
public class SemesterAnalyticsController {
    private final SemesterAnalyticsService analytics;

    @GetMapping("/semester")
    public ResponseEntity<ApiResponseWrapper<Map<String, Object>>> semester(
            @RequestParam(required = false) String roundId, @RequestParam(required = false) String compare,
            @RequestParam(required = false) String lecturerId, @RequestParam(required = false) String stage,
            @RequestParam(required = false) String riskLevel, Authentication auth) {
        if (auth == null || auth.getAuthorities().stream().noneMatch(a ->
                a.getAuthority().equals("ROLE_ADMIN") || a.getAuthority().equals("ROLE_FACULTY_STAFF")))
            throw new AccessDeniedException("Không có quyền xem thống kê học kỳ");
        List<String> compareIds = compare == null || compare.isBlank() ? List.of() : Arrays.stream(compare.split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList();
        return ok(analytics.analytics(new SemesterAnalyticsService.Filters(roundId, compareIds, lecturerId, stage, riskLevel)));
    }
}
