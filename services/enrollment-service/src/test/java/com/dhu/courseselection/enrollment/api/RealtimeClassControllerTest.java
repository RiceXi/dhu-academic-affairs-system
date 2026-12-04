package com.dhu.courseselection.enrollment.api;

import static org.assertj.core.api.Assertions.assertThat;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class RealtimeClassControllerTest {
    @Test
    void capacityIncludesHoldsAndRosterPagesExcludeWithdrawals() {
        var source = new DriverManagerDataSource("jdbc:h2:mem:classview;MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        Flyway.configure().dataSource(source).locations("classpath:db/enrollment").load().migrate();
        var sql = new JdbcTemplate(source);
        sql.update("INSERT INTO rt_class(class_id,round_id,capacity,occupied) VALUES (11,1,5,3)");
        for (String subject : new String[]{"s1","s2","s3"}) {
            sql.update("INSERT INTO rt_student VALUES (?,10,0)", subject);
            sql.update("INSERT INTO rt_enrollment VALUES (?,?,1,11,?)", "e" + subject, subject, !subject.equals("s3"));
        }
        sql.update("INSERT INTO rt_event(event_id,student_id,trace_id,event_json) VALUES ('w3','s3','trace','{}')");
        sql.update("INSERT INTO rt_release(withdrawal_id,class_id,due_at) VALUES ('w3',11,100)");
        var controller = new RealtimeClassController(source);
        assertThat(controller.capacity(11).data()).isEqualTo(new RealtimeClassController.Capacity(11,5,3,2,2,1));
        var first = controller.roster(11,null,1).data();
        assertThat(first.items()).containsExactly(new RealtimeClassController.Entry("es1","s1"));
        var second = controller.roster(11,first.nextCursor(),1).data();
        assertThat(second.items()).containsExactly(new RealtimeClassController.Entry("es2","s2"));
        assertThat(second.nextCursor()).isNull();
    }
}
