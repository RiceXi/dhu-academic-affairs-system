package com.dhu.courseselection.campus.academic;

import com.dhu.courseselection.campus.audit.AuditLogService;
import com.dhu.courseselection.common.api.BusinessException;
import com.dhu.courseselection.common.api.ErrorCode;
import com.dhu.courseselection.common.api.PageResponse;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static com.dhu.courseselection.campus.academic.AcademicResource.CLASS_GROUPS;
import static com.dhu.courseselection.campus.academic.AcademicResource.TERMS;

@Service
class AcademicDataService {

    private static final RowMapper<AcademicRecord> RECORD_MAPPER = (row, rowNumber) -> new AcademicRecord(
            row.getLong("id"),
            row.getString("code"),
            row.getString("name"),
            row.getObject("parent_id", Long.class),
            row.getObject("grade_year", Integer.class),
            row.getObject("starts_on", LocalDate.class),
            row.getObject("ends_on", LocalDate.class),
            row.getBoolean("active"),
            row.getLong("version")
    );

    private final JdbcClient jdbc;
    private final AuditLogService audit;

    AcademicDataService(JdbcClient jdbc, AuditLogService audit) {
        this.jdbc = jdbc;
        this.audit = audit;
    }

    @Transactional(readOnly = true)
    public PageResponse<AcademicRecord> list(AcademicResource resource, String code, int page, int size) {
        if (page < 1 || size < 1 || size > 100) {
            throw invalid("page 必须从 1 开始，size 必须在 1 到 100 之间");
        }
        String where = code == null ? "" : " WHERE code = :code";
        Map<String, Object> filter = code == null ? Map.of() : Map.of("code", code.strip().toUpperCase(Locale.ROOT));
        long total = jdbc.sql("SELECT COUNT(*) FROM " + resource.table + where)
                .params(filter)
                .query(Long.class)
                .single();
        List<AcademicRecord> records = jdbc.sql(select(resource) + where + " ORDER BY id LIMIT :size OFFSET :offset")
                .params(filter)
                .param("size", size)
                .param("offset", (page - 1L) * size)
                .query(RECORD_MAPPER)
                .list();
        return new PageResponse<>(records, total, page, size);
    }

    @Transactional(readOnly = true)
    public AcademicRecord get(AcademicResource resource, long id) {
        return jdbc.sql(select(resource) + " WHERE id = :id")
                .param("id", id)
                .query(RECORD_MAPPER)
                .optional()
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "教务记录不存在"));
    }

    @Transactional
    public AcademicRecord create(AcademicResource resource, AcademicRecord.WriteRequest request, String actor) {
        if (request.version() != null) {
            throw invalid("新增记录不接受 version");
        }
        validate(resource, request);
        Map<String, Object> fields = fields(resource, request);
        List<String> placeholders = fields.keySet().stream().map(column -> ":" + column).toList();
        String sql = "INSERT INTO " + resource.table + " (" + String.join(", ", fields.keySet())
                + ") VALUES (" + String.join(", ", placeholders) + ")";
        var key = new GeneratedKeyHolder();
        try {
            jdbc.sql(sql).params(fields).update(key, "id");
        } catch (DuplicateKeyException exception) {
            throw conflict("该编号已存在");
        }

        Number generated = key.getKey();
        if (generated == null) {
            throw new IllegalStateException("Missing generated academic record ID");
        }
        long id = generated.longValue();
        audit.recordInCurrentTransaction("ACADEMIC_CREATE", actor, resource.path + "/" + id);
        return get(resource, id);
    }

    @Transactional
    public AcademicRecord update(
            AcademicResource resource, long id, AcademicRecord.WriteRequest request, String actor
    ) {
        if (request.version() == null) {
            throw invalid("更新记录时必须提供 version");
        }
        AcademicRecord existing = get(resource, id);
        if (existing.version() != request.version()) {
            throw conflict("记录已被修改，请刷新后重试");
        }
        if (!existing.code().equals(request.code())) {
            throw invalid("记录编号不可修改");
        }
        validate(resource, request);
        Map<String, Object> fields = fields(resource, request);
        fields.remove("code");
        List<String> assignments = new ArrayList<>();
        for (String column : fields.keySet()) {
            assignments.add(column + " = :" + column);
        }
        assignments.add("version = version + 1");
        assignments.add("updated_at = CURRENT_TIMESTAMP");
        String sql = "UPDATE " + resource.table + " SET " + String.join(", ", assignments)
                + " WHERE id = :id AND version = :expected_version";
        int updated = jdbc.sql(sql)
                .params(fields)
                .param("id", id)
                .param("expected_version", request.version())
                .update();
        if (updated == 0) {
            throw conflict("记录已被修改，请刷新后重试");
        }
        audit.recordInCurrentTransaction("ACADEMIC_UPDATE", actor, resource.path + "/" + id);
        return get(resource, id);
    }

    private void validate(AcademicResource resource, AcademicRecord.WriteRequest request) {
        if ((resource == CLASS_GROUPS) != (request.gradeYear() != null)) {
            throw invalid("gradeYear 仅在班级记录中必填");
        }
        if (resource == TERMS) {
            if (request.startsOn() == null || request.endsOn() == null
                    || request.startsOn().isBefore(LocalDate.of(1000, 1, 1))
                    || request.endsOn().isAfter(LocalDate.of(9999, 12, 31))
                    || request.startsOn().isAfter(request.endsOn())) {
                throw invalid("学期起止日期无效");
            }
        } else if (request.startsOn() != null || request.endsOn() != null) {
            throw invalid("仅学期记录可以设置起止日期");
        }
        if ((resource.parent != null) != (request.parentId() != null)) {
            throw invalid("此记录的 parentId 不符合所属关系");
        }
        if (resource.parent != null && !jdbc.sql("SELECT 1 FROM " + resource.parent.table + " WHERE id = :id")
                .param("id", request.parentId())
                .query(Integer.class)
                .optional()
                .isPresent()) {
            throw invalid("所属教务记录不存在");
        }
    }

    private Map<String, Object> fields(AcademicResource resource, AcademicRecord.WriteRequest request) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("code", request.code());
        fields.put("name", request.name().strip());
        fields.put("active", request.active());
        if (resource.parent != null) {
            fields.put(resource.parentColumn, request.parentId());
        }
        if (resource == CLASS_GROUPS) {
            fields.put("grade_year", request.gradeYear());
        }
        if (resource == TERMS) {
            fields.put("starts_on", request.startsOn());
            fields.put("ends_on", request.endsOn());
        }
        return fields;
    }

    private String select(AcademicResource resource) {
        String parent = resource.parentColumn == null ? "NULL" : resource.parentColumn;
        String grade = resource == CLASS_GROUPS ? "grade_year" : "NULL AS grade_year";
        String dates = resource == TERMS ? "starts_on, ends_on" : "NULL AS starts_on, NULL AS ends_on";
        return "SELECT id, code, name, " + parent + " AS parent_id, " + grade + ", " + dates
                + ", active, version FROM " + resource.table;
    }

    private BusinessException invalid(String message) {
        return new BusinessException(ErrorCode.VALIDATION_ERROR, message);
    }

    private BusinessException conflict(String message) {
        return new BusinessException(ErrorCode.CONFLICT, message);
    }
}
