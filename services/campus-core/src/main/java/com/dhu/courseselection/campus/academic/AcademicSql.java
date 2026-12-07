package com.dhu.courseselection.campus.academic;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;

final class AcademicSql {
    private AcademicSql() {
    }

    static long ensureCourse(JdbcClient jdbc, String code, String name) {
        jdbc.sql("INSERT INTO course (code, name) VALUES (:code, :name) ON DUPLICATE KEY UPDATE code = code")
                .param("code", code).param("name", name).update();
        // A locking read also sees a course created after this transaction's snapshot.
        return jdbc.sql("SELECT id FROM course WHERE code = :code FOR UPDATE")
                .param("code", code).query(Long.class).single();
    }

    static long insertWithKey(JdbcClient.StatementSpec statement) {
        var holder = new GeneratedKeyHolder();
        statement.update(holder, "id");
        Number key = holder.getKey();
        if (key == null) throw new IllegalStateException("Missing generated academic record ID");
        return key.longValue();
    }
}
