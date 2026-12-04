package com.dhu.courseselection.enrollment.api;

import com.dhu.courseselection.common.api.ApiResponse;
import com.dhu.courseselection.common.api.BusinessException;
import com.dhu.courseselection.common.api.ErrorCode;
import com.dhu.courseselection.common.web.TraceIdFilter;
import java.util.List;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Confirmed, enrollment-owned SQL facts for the academic administrator. */
@RestController
@RequestMapping("/api/v1/admin/enrollment/classes")
@ConditionalOnProperty(name = "enrollment.realtime.enabled", havingValue = "true")
public class RealtimeClassController {
    private final JdbcTemplate sql;

    public RealtimeClassController(@Qualifier("realtimeDataSource") DataSource source) {
        this.sql = new JdbcTemplate(source);
    }

    @GetMapping("/{classId}/capacity")
    ApiResponse<Capacity> capacity(@PathVariable long classId) {
        if (classId <= 0) throw new BusinessException(ErrorCode.VALIDATION_ERROR);
        var rows = sql.query("""
                SELECT capacity, occupied,
                    (SELECT COUNT(*) FROM rt_enrollment e WHERE e.class_id=c.class_id AND e.active=TRUE),
                    (SELECT COUNT(*) FROM rt_release r WHERE r.class_id=c.class_id AND r.sql_released=FALSE)
                FROM rt_class c WHERE class_id=?
                """, (rs, index) -> new Capacity(classId, rs.getInt(1), rs.getInt(2),
                        rs.getInt(1) - rs.getInt(2), rs.getInt(3), rs.getInt(4)), classId);
        if (rows.isEmpty()) throw new BusinessException(ErrorCode.NOT_FOUND);
        return ApiResponse.success(rows.getFirst(), TraceIdFilter.currentTraceId());
    }

    @GetMapping("/{classId}/roster")
    ApiResponse<Roster> roster(@PathVariable long classId, @RequestParam(required = false) String after,
            @RequestParam(defaultValue = "50") int limit) {
        if (classId <= 0 || limit < 1 || limit > 100 || (after != null && after.length() > 128)) {
            throw new BusinessException(ErrorCode.VALIDATION_ERROR);
        }
        if (sql.queryForList("SELECT class_id FROM rt_class WHERE class_id=?", Long.class, classId).isEmpty()) {
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }
        var rows = sql.query("""
                SELECT enrollment_id,student_id FROM rt_enrollment
                WHERE class_id=? AND active=TRUE AND enrollment_id>? ORDER BY enrollment_id LIMIT ?
                """, (rs, index) -> new Entry(rs.getString(1), rs.getString(2)),
                classId, after == null ? "" : after, limit + 1);
        boolean more = rows.size() > limit;
        var items = List.copyOf(rows.subList(0, Math.min(limit, rows.size())));
        return ApiResponse.success(new Roster(items, more ? items.getLast().enrollmentId() : null),
                TraceIdFilter.currentTraceId());
    }

    public record Capacity(long teachingClassId, int capacity, int occupied, int available,
                           int activeEnrollments, int heldSeats) {}
    public record Entry(String enrollmentId, String studentSubject) {}
    public record Roster(List<Entry> items, String nextCursor) {}
}
