package com.dhu.courseselection.enrollment.realtime.events;

import com.dhu.courseselection.enrollment.realtime.Reservation;
import com.dhu.courseselection.enrollment.realtime.RealtimeLedger;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.ArrayList;
import java.util.Objects;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

final class DeliveryStore {
    private final JdbcTemplate sql;
    private final TransactionTemplate tx;
    private final ObjectMapper mapper;

    DeliveryStore(DataSource source, ObjectMapper mapper) {
        this.sql = new JdbcTemplate(source);
        this.tx = new TransactionTemplate(new DataSourceTransactionManager(source));
        this.tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.mapper = mapper;
    }

    static void migrate(DataSource source) {
        Flyway.configure().dataSource(source).locations("classpath:db/enrollment")
                .javaMigrations(new V2__Exact_identifiers_and_waitlist_rounds())
                .table("rt_schema_history").load().migrate();
    }

    String encode(RealtimeEvent event) {
        try {
            return mapper.writeValueAsString(event);
        } catch (JsonProcessingException ex) {
            throw new IllegalArgumentException("Invalid enrollment event");
        }
    }

    RealtimeEvent decode(String json) {
        try {
            return mapper.readValue(json, RealtimeEvent.class);
        } catch (JsonProcessingException ex) {
            throw new IllegalArgumentException("Invalid enrollment event");
        }
    }

    private List<RealtimeEvent> events(String query, Object... args) {
        return sql.query(query, (rs,i) -> decode(rs.getString(1)), args);
    }

    Reservation find(String student, String id) {
        var confirmed = events("SELECT event_json FROM rt_event WHERE student_id=? AND event_id=?", student,id);
        if (!confirmed.isEmpty()) return ownedStatus(confirmed.getFirst(),student,"CONFIRMED");
        var repairs = events("SELECT event_json FROM rt_repair WHERE student_id=? AND event_id=? AND resolved=FALSE LIMIT 1",student,id);
        return repairs.isEmpty() ? null : ownedStatus(repairs.getFirst(),student,"NEED_RECONCILE");
    }

    private Reservation ownedStatus(RealtimeEvent event,String student,String status) {
        return event.payload().student().equals(student) ? event.status(status) : null;
    }

    void apply(RealtimeEvent e) {
        // This read is just a fast path. The primary key serializes concurrent deliveries.
        if (alreadyApplied(e)) return;
        try {
            tx.executeWithoutResult(ignored -> {
                sql.update("INSERT INTO rt_event(event_id,student_id,trace_id,event_json) VALUES (?,?,?,?)",
                        e.eventId(),e.payload().student(),e.traceId(),encode(e));
                applyBusiness(e.payload());
            });
        } catch (DuplicateKeyException duplicate) {
            if (!alreadyApplied(e)) throw duplicate;
        }
    }

    private boolean alreadyApplied(RealtimeEvent incoming) {
        var prior = events("SELECT event_json FROM rt_event WHERE event_id=?",incoming.eventId());
        if (prior.isEmpty()) return false;
        // Retry envelopes can have different trace/timestamps. Only immutable business input is compared.
        require(prior.getFirst().status("CONFIRMED").equals(incoming.status("CONFIRMED")));
        return true;
    }

    private void applyBusiness(Reservation r) {
        var students = sql.queryForList("SELECT student_id FROM rt_student WHERE student_id=? FOR UPDATE",String.class,r.student());
        require(students.size() == 1 && students.getFirst().equals(r.student()));
        var costs = sql.queryForList("SELECT credit_cost FROM rt_class WHERE class_id=? FOR UPDATE",Integer.class,r.teachingClassId());
        require(costs.size() == 1);
        int cost = costs.getFirst();
        switch (r.operation()) {
            case "REGISTER" -> {
                checkRegistrationRules(r);
                require(sql.update("UPDATE rt_class SET occupied=occupied+1 WHERE class_id=? AND occupied<capacity",r.teachingClassId()) == 1);
                if (cost != 0) require(sql.update("UPDATE rt_student SET used_credits=used_credits+? WHERE student_id=? AND used_credits+?<=max_credits",
                        cost,r.student(),cost) == 1);
                sql.update("INSERT INTO rt_enrollment(enrollment_id,student_id,round_id,class_id,active) VALUES (?,?,?,?,TRUE)",
                        r.enrollmentId(),r.student(),r.roundId(),r.teachingClassId());
            }
            case "WITHDRAW" -> {
                require(count("SELECT COUNT(*) FROM rt_permission WHERE student_id=? AND class_id=? AND can_withdraw=TRUE",r.student(),r.teachingClassId()) == 1);
                require(sql.update("UPDATE rt_enrollment SET active=FALSE WHERE enrollment_id=? AND student_id=? AND class_id=? AND active=TRUE",
                        r.enrollmentId(),r.student(),r.teachingClassId()) == 1);
                if (cost != 0) require(sql.update("UPDATE rt_student SET used_credits=used_credits-? WHERE student_id=? AND used_credits>=?",cost,r.student(),cost) == 1);
                if (r.releaseAt() == null) decrementOccupied(r.teachingClassId());
                else sql.update("INSERT INTO rt_release(withdrawal_id,class_id,due_at) VALUES (?,?,?)",r.requestId(),r.teachingClassId(),r.releaseAt());
            }
            case "WAITLIST" -> {
                require(count("SELECT COUNT(*) FROM rt_permission WHERE student_id=? AND class_id=? AND can_register=TRUE",
                        r.student(),r.teachingClassId()) == 1);
                sql.update("INSERT INTO rt_waitlist(student_id,round_id,class_id,join_id) VALUES (?,?,?,?)",
                        r.student(),r.roundId(),r.teachingClassId(),r.enrollmentId());
            }
            case "CANCEL_WAITLIST" -> require(sql.update("DELETE FROM rt_waitlist WHERE student_id=? AND round_id=? AND class_id=? AND join_id=?",
                    r.student(),r.roundId(),r.teachingClassId(),r.enrollmentId()) == 1);
            default -> throw new IllegalArgumentException("Unknown operation");
        }
    }

    private void checkRegistrationRules(Reservation r) {
        require(count("SELECT COUNT(*) FROM rt_permission WHERE student_id=? AND class_id=? AND can_register=TRUE",r.student(),r.teachingClassId()) == 1);
        require(count("SELECT COUNT(*) FROM rt_enrollment WHERE student_id=? AND class_id=? AND active=TRUE",r.student(),r.teachingClassId()) == 0);
        require(count("SELECT COUNT(*) FROM rt_waitlist WHERE student_id=? AND round_id=? AND class_id=?",r.student(),r.roundId(),r.teachingClassId()) == 0);
        require(count("""
                SELECT COUNT(*) FROM rt_enrollment e JOIN rt_class_token owned ON owned.class_id=e.class_id
                JOIN rt_class_token wanted ON wanted.conflict_token=owned.conflict_token
                WHERE e.student_id=? AND e.active=TRUE AND wanted.class_id=?
                """,r.student(),r.teachingClassId()) == 0);
    }

    private int count(String query, Object... args) {
        return Objects.requireNonNull(sql.queryForObject(query,Integer.class,args));
    }

    private static void require(boolean ok) {
        if (!ok) throw new IllegalStateException("Enrollment snapshot or event precondition mismatch");
    }

    private void decrementOccupied(long classId) {
        require(sql.update("UPDATE rt_class SET occupied=occupied-1 WHERE class_id=? AND occupied>0",classId) == 1);
    }

    List<RealtimeEvent> toSync(int limit) {
        return events("SELECT event_json FROM rt_event WHERE redis_synced=FALSE AND sync_after<=? ORDER BY sync_after,committed_at,event_id LIMIT ?",
                System.currentTimeMillis(),limit);
    }

    void syncDone(String id) {
        sql.update("UPDATE rt_event SET redis_synced=TRUE WHERE event_id=?",id);
    }

    void syncLater(String id, long time) {
        sql.update("UPDATE rt_event SET sync_after=? WHERE event_id=?",time,id);
    }

    List<RealtimeEvent> releaseDue(long now, int limit) {
        var candidates = events("""
                SELECT e.event_json FROM rt_release h JOIN rt_event e ON e.event_id=h.withdrawal_id
                WHERE h.due_at<=? AND h.retry_after<=? AND h.redis_released=FALSE
                ORDER BY h.retry_after,h.due_at,h.withdrawal_id LIMIT ?
                """,now,now,limit);
        var ready = new ArrayList<RealtimeEvent>(candidates.size());
        for (var e : candidates) {
            try {
                tx.executeWithoutResult(ignored -> {
                    if (sql.update("UPDATE rt_release SET sql_released=TRUE WHERE withdrawal_id=? AND sql_released=FALSE",
                            e.eventId()) == 1) decrementOccupied(e.payload().teachingClassId());
                });
                ready.add(e);
            } catch (IllegalStateException inconsistentClass) {
                // Keep this hold; the capacity audit records the discrepancy. Other classes can progress.
                releaseLater(e.eventId(),now+60000);
            }
        }
        return ready;
    }

    void releaseSynced(String id) {
        sql.update("UPDATE rt_release SET redis_released=TRUE WHERE withdrawal_id=? AND sql_released=TRUE",id);
    }

    void releaseLater(String id,long time) {
        sql.update("UPDATE rt_release SET retry_after=? WHERE withdrawal_id=?",time,id);
    }

    void recordDeadLetter(String coordinate, RealtimeEvent event) {
        String key = "kafka:" + coordinate;
        try {
            sql.update("INSERT INTO rt_repair(repair_key,reason,event_id,student_id,event_json,detail) VALUES (?,?,?,?,?,?)",
                    key,event == null ? "INVALID_EVENT" : "DELIVERY",event == null ? null : event.eventId(),
                    event == null ? null : event.payload().student(),event == null ? null : encode(event),coordinate);
        } catch (DuplicateKeyException duplicate) {
            // The unique key is the DLT record coordinate. A repeat cannot replace prior resolution.
        }
    }

    record Repair(String key, RealtimeEvent event) {}

    List<Repair> pendingRepairs(long now,int limit) {
        return sql.query("SELECT repair_key,event_json FROM rt_repair WHERE reason='DELIVERY' AND resolved=FALSE AND retry_after<=? ORDER BY retry_after,repair_key LIMIT ?",
                (rs,i) -> new Repair(rs.getString(1),decode(rs.getString(2))),now,limit);
    }

    void deferRepair(String key,long time) {
        sql.update("UPDATE rt_repair SET attempts=attempts+1,retry_after=? WHERE repair_key=? AND resolved=FALSE",time,key);
    }

    void resolve(String key) {
        sql.update("UPDATE rt_repair SET resolved=TRUE,resolved_at=CURRENT_TIMESTAMP WHERE repair_key=? AND resolved=FALSE",key);
    }

    long reconcile(long after,int limit,RealtimeLedger redis) {
        var classes = sql.queryForList("SELECT class_id FROM rt_class WHERE class_id>? ORDER BY class_id LIMIT ?",Long.class,after,limit);
        for (long id : classes) {
            tx.executeWithoutResult(ignored -> {
                var row = sql.queryForMap("SELECT round_id,capacity,occupied FROM rt_class WHERE class_id=? FOR UPDATE",id);
                long round = ((Number)row.get("round_id")).longValue();
                int capacity = ((Number)row.get("capacity")).intValue();
                int occupied = ((Number)row.get("occupied")).intValue();
                int active = count("SELECT COUNT(*) FROM rt_enrollment WHERE class_id=? AND active=TRUE",id);
                int held = count("SELECT COUNT(*) FROM rt_release WHERE class_id=? AND sql_released=FALSE",id);
                Integer available = redis.idleAvailability(round,id);
                String key = "class:" + id;
                if (occupied != active + held || (available != null && available != capacity - occupied)) {
                    String detail = "capacity=" + capacity + ",occupied=" + occupied + ",active=" + active
                            + ",held=" + held + ",idleRedis=" + available;
                    sql.update("""
                            INSERT INTO rt_repair(repair_key,reason,detail) VALUES (?,'CAPACITY_DRIFT',?)
                            ON DUPLICATE KEY UPDATE resolved=FALSE,resolved_at=NULL,detail=?
                            """,key,detail,detail);
                    // Only the explicitly pinned, paused, idle Redis generation may accept this CAS.
                    if (occupied == active + held && available != null
                            && redis.repairIdleAvailability(round,id,available,capacity-occupied)) resolve(key);
                } else if (available != null) resolve(key);
            });
        }
        return classes.size() == limit ? classes.getLast() : 0L;
    }
}
