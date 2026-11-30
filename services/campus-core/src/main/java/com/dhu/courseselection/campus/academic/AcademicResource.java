package com.dhu.courseselection.campus.academic;

import com.dhu.courseselection.common.api.BusinessException;
import com.dhu.courseselection.common.api.ErrorCode;

import java.util.Arrays;

enum AcademicResource {
    TERMS("terms", "academic_term"),
    DEPARTMENTS("departments", "department"),
    MAJORS("majors", "major", DEPARTMENTS, "department_id"),
    CLASS_GROUPS("class-groups", "class_group", MAJORS, "major_id"),
    STUDENTS("students", "student", CLASS_GROUPS, "class_group_id"),
    TEACHERS("teachers", "teacher", DEPARTMENTS, "department_id");

    final String path;
    final String table;
    final AcademicResource parent;
    final String parentColumn;

    AcademicResource(String path, String table) {
        this(path, table, null, null);
    }

    AcademicResource(String path, String table, AcademicResource parent, String parentColumn) {
        this.path = path;
        this.table = table;
        this.parent = parent;
        this.parentColumn = parentColumn;
    }

    static AcademicResource fromPath(String path) {
        return Arrays.stream(values())
                .filter(resource -> resource.path.equals(path))
                .findFirst()
                .orElseThrow(() -> new BusinessException(ErrorCode.NOT_FOUND, "未知教务资源"));
    }
}
