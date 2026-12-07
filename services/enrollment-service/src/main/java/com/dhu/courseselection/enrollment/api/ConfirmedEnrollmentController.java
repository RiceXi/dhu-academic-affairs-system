package com.dhu.courseselection.enrollment.api;

import com.dhu.courseselection.common.api.ApiResponse;
import com.dhu.courseselection.common.api.BusinessException;
import com.dhu.courseselection.common.api.ErrorCode;
import com.dhu.courseselection.common.web.TraceIdFilter;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import javax.sql.DataSource;
import java.util.List;
import java.util.Objects;

@RestController
@RequestMapping(ConfirmedEnrollmentController.PATH)
@ConditionalOnProperty(name = "enrollment.realtime.enabled", havingValue = "true")
public class ConfirmedEnrollmentController {
    static final String PATH = "/api/v1/enrollment/me/teaching-classes";
    private final JdbcTemplate sql;

    public ConfirmedEnrollmentController(@Qualifier("realtimeDataSource") DataSource source) {
        this.sql = new JdbcTemplate(source);
    }

    @GetMapping
    ApiResponse<ConfirmedClasses> teachingClasses(@AuthenticationPrincipal Jwt jwt, HttpServletResponse response) {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
        var rows = sql.query("""
                SELECT DISTINCT e.class_id
                FROM rt_student s
                LEFT JOIN rt_enrollment e ON e.student_id = s.student_id AND e.active = TRUE
                WHERE s.student_id = ? ORDER BY e.class_id
                """, (row, index) -> row.getObject("class_id", Long.class), jwt.getSubject());
        if (rows.isEmpty()) {
            throw new BusinessException(ErrorCode.ENROLLMENT_UNAVAILABLE, "学生选课结果尚未加载");
        }
        var classIds = rows.stream().filter(Objects::nonNull).toList();
        return ApiResponse.success(new ConfirmedClasses(classIds), TraceIdFilter.currentTraceId());
    }

    @ExceptionHandler({DataAccessResourceFailureException.class, TransientDataAccessException.class})
    public ResponseEntity<ApiResponse<Void>> unavailable() {
        var error = ErrorCode.ENROLLMENT_UNAVAILABLE;
        return ResponseEntity.status(error.httpStatus()).body(
                ApiResponse.error(error, error.defaultMessage(), TraceIdFilter.currentTraceId()));
    }

    public record ConfirmedClasses(List<Long> teachingClassIds) {
    }
}
