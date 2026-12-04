package com.dhu.courseselection.enrollment.realtime.events;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.Connection;
import java.util.List;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

/** Upgrade deployments of the initial delivery schema without discarding active waitlist entries. */
public final class V2__Exact_identifiers_and_waitlist_rounds extends BaseJavaMigration {
    @Override
    public void migrate(Context context) throws Exception {
        Connection connection = context.getConnection();
        boolean mysql = "MySQL".equals(connection.getMetaData().getDatabaseProductName());
        try (var ddl = connection.createStatement()) {
            if (mysql) {
                // Match Redis's byte-sensitive identity, including letter case, accents and trailing spaces.
                for (String table : List.of("rt_student","rt_permission","rt_class_token","rt_enrollment",
                        "rt_waitlist","rt_event","rt_release","rt_repair")) {
                    ddl.execute("ALTER TABLE " + table + " CONVERT TO CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_bin");
                }
                // MySQL 8 parses column-level REFERENCES but requires table-level foreign keys for enforcement.
                ddl.execute("ALTER TABLE rt_permission ADD FOREIGN KEY(student_id) REFERENCES rt_student(student_id), ADD FOREIGN KEY(class_id) REFERENCES rt_class(class_id)");
                ddl.execute("ALTER TABLE rt_class_token ADD FOREIGN KEY(class_id) REFERENCES rt_class(class_id)");
                ddl.execute("ALTER TABLE rt_enrollment ADD FOREIGN KEY(student_id) REFERENCES rt_student(student_id), ADD FOREIGN KEY(class_id) REFERENCES rt_class(class_id)");
                ddl.execute("ALTER TABLE rt_release ADD FOREIGN KEY(withdrawal_id) REFERENCES rt_event(event_id), ADD FOREIGN KEY(class_id) REFERENCES rt_class(class_id)");
            }
            ddl.execute("ALTER TABLE rt_waitlist ADD COLUMN round_id BIGINT");
            var mapper = new ObjectMapper();
            try (var select = connection.createStatement();
                 var rows = select.executeQuery("SELECT w.join_id,e.event_json FROM rt_waitlist w LEFT JOIN rt_event e ON e.event_id=w.join_id");
                 var update = connection.prepareStatement("UPDATE rt_waitlist SET round_id=? WHERE join_id=?")) {
                while (rows.next()) {
                    String json = rows.getString(2);
                    if (json == null) throw new IllegalStateException("Waitlist row lacks a matching accepted event");
                    long round = mapper.readTree(json).path("payload").path("roundId").asLong();
                    if (round <= 0) throw new IllegalStateException("Accepted event lacks its round");
                    update.setLong(1,round);
                    update.setString(2,rows.getString(1));
                    update.executeUpdate();
                }
            }
            ddl.execute("ALTER TABLE rt_waitlist MODIFY COLUMN round_id BIGINT NOT NULL");
            ddl.execute("ALTER TABLE rt_waitlist DROP PRIMARY KEY");
            ddl.execute("ALTER TABLE rt_waitlist ADD PRIMARY KEY(student_id,round_id,class_id)");
            ddl.execute("ALTER TABLE rt_waitlist ADD FOREIGN KEY(student_id) REFERENCES rt_student(student_id)");
            ddl.execute("ALTER TABLE rt_waitlist ADD FOREIGN KEY(class_id) REFERENCES rt_class(class_id)");
        }
    }
}
