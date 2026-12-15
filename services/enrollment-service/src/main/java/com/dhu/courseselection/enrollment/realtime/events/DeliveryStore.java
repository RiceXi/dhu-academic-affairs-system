package com.dhu.courseselection.enrollment.realtime.events;

import com.dhu.courseselection.enrollment.realtime.Reservation;
import com.dhu.courseselection.enrollment.realtime.RealtimeLedger;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
        var committed = decisions("SELECT event_json,rejected FROM rt_event WHERE student_id=? AND event_id=?",student,id);
        if (!committed.isEmpty()) {
            Decision decision = committed.getFirst();
            return ownedStatus(decision.event(),student,decision.rejected() ? "REJECTED" : "CONFIRMED");
        }
        var repairs = events("SELECT event_json FROM rt_repair WHERE student_id=? AND event_id=? AND resolved=FALSE LIMIT 1",student,id);
        return repairs.isEmpty() ? null : ownedStatus(repairs.getFirst(),student,"NEED_RECONCILE");
    }

    private Reservation ownedStatus(RealtimeEvent event,String student,String status) {
        return event.payload().student().equals(student) ? event.status(status) : null;
    }

    record Decision(RealtimeEvent event, boolean rejected) {}

    private List<Decision> decisions(String query, Object... args) {
        return sql.query(query, (rs, i) -> new Decision(decode(rs.getString(1)),rs.getBoolean(2)), args);
    }

    Decision apply(RealtimeEvent e) {
        return decide(e,false);
    }

    // Keep the first occurrence in Kafka order. Redelivery can change the trace and timestamp,
    // but never the reservation facts. The event PK still arbitrates a concurrent repair/insert.
    List<Decision> applyBatch(List<RealtimeEvent> batch) {
        if (batch.isEmpty()) return List.of();
        return tx.execute(ignored -> {
            var pending = new LinkedHashMap<String,RealtimeEvent>();
            for (var event : batch) {
                var first = pending.putIfAbsent(event.eventId(), event);
                if (first != null) requireSamePayload(first, event);
            }
            var results = new HashMap<String,Decision>();
            var previous = decisions("SELECT event_json,rejected FROM rt_event WHERE event_id IN ("
                    + placeholders(pending.size()) + ")", pending.keySet().toArray());
            for (var decision : previous) {
                String id = decision.event().eventId();
                requireSamePayload(decision.event(), pending.remove(id));
                results.put(id, decision);
            }
            if (!pending.isEmpty()) {
                var events = List.copyOf(pending.values());
                insertEvents(events);
                for (var decision : applyInserted(events)) results.put(decision.event().eventId(), decision);
            }
            return batch.stream().map(event -> Objects.requireNonNull(results.get(event.eventId()))).toList();
        });
    }

    private void insertEvents(List<RealtimeEvent> events) {
        var parameters = new ArrayList<Object>(events.size() * 4);
        for (var event : events) {
            parameters.add(event.eventId());
            parameters.add(event.payload().student());
            parameters.add(event.traceId());
            parameters.add(encode(event));
        }
        sql.update("INSERT INTO rt_event(event_id,student_id,trace_id,event_json) VALUES "
                + String.join(",", Collections.nCopies(events.size(), "(?,?,?,?)")), parameters.toArray());
    }

    private static String placeholders(int count) {
        return String.join(",", Collections.nCopies(count, "?"));
    }

    private static void requireSamePayload(RealtimeEvent previous, RealtimeEvent incoming) {
        require(incoming != null && previous.payload().equals(incoming.payload()));
    }

    // A verified operator rejection competes for the same event PK as every queued or late delivery.
    Decision decide(RealtimeEvent e, boolean rejectRequested) {
        Decision previous = previousDecision(e);
        if (previous != null) return previous;
        try {
            return tx.execute(ignored -> {
                sql.update("INSERT INTO rt_event(event_id,student_id,trace_id,event_json,rejected) VALUES (?,?,?,?,?)",
                        e.eventId(),e.payload().student(),e.traceId(),encode(e),rejectRequested);
                if (rejectRequested) return new Decision(e,true);
                return applyInserted(List.of(e)).getFirst();
            });
        } catch (DuplicateKeyException duplicate) {
            Decision winner = previousDecision(e);
            if (winner == null) throw duplicate;
            return winner;
        }
    }

    private Decision previousDecision(RealtimeEvent incoming) {
        var prior = decisions("SELECT event_json,rejected FROM rt_event WHERE event_id=?",incoming.eventId());
        if (prior.isEmpty()) return null;
        Decision winner = prior.getFirst();
        // Every v1 event has a PENDING payload. Its identity excludes transport timestamps and tracing.
        requireSamePayload(winner.event(), incoming);
        return winner;
    }

    private record Target(String student, long classId) {}
    private record Grant(boolean register, boolean withdraw) {}

    // Lock the same student and class rows as the single-event path, in a stable order.
    // Only frozen policy and costs are prefetched. Mutable checks still see all earlier writes.
    private Map<Long,Integer> lockStudentsAndClasses(List<RealtimeEvent> events) {
        var students = new HashSet<String>();
        var classes = new HashSet<Long>();
        for (var event : events) {
            Reservation r = event.payload();
            students.add(r.student());
            classes.add(r.teachingClassId());
        }
        var locked = sql.queryForList("SELECT student_id FROM rt_student WHERE student_id IN ("
                + placeholders(students.size()) + ") ORDER BY student_id FOR UPDATE", String.class, students.toArray());
        require(students.equals(new HashSet<>(locked)));
        var costs = new HashMap<Long,Integer>();
        sql.query("SELECT class_id,credit_cost FROM rt_class WHERE class_id IN ("
                + placeholders(classes.size()) + ") ORDER BY class_id FOR UPDATE",
                rs -> { costs.put(rs.getLong(1), rs.getInt(2)); }, classes.toArray());
        require(classes.equals(costs.keySet()));
        return costs;
    }

    private List<Decision> applyInserted(List<RealtimeEvent> events) {
        var costs = lockStudentsAndClasses(events);
        var grants = grantsFor(events);
        var decisions = new ArrayList<Decision>(events.size());
        for (var event : events) {
            var r = event.payload();
            Grant grant = grants.get(new Target(r.student(), r.teachingClassId()));
            boolean allowed = switch (r.operation()) {
                case "CANCEL_WAITLIST" -> true;
                case "WITHDRAW" -> grant.withdraw();
                default -> grant.register();
            };
            if (allowed) applyBusiness(r, costs.get(r.teachingClassId()));
            else sql.update("UPDATE rt_event SET rejected=TRUE WHERE event_id=?", event.eventId());
            decisions.add(new Decision(event, !allowed));
        }
        return decisions;
    }

    private Map<Target,Grant> grantsFor(List<RealtimeEvent> events) {
        var targets = new HashSet<Target>();
        for (var event : events) {
            var r = event.payload();
            if (!r.operation().equals("CANCEL_WAITLIST")) targets.add(new Target(r.student(), r.teachingClassId()));
        }
        if (targets.isEmpty()) return Map.of();
        var parameters = new ArrayList<Object>(targets.size() * 2);
        for (var target : targets) {
            parameters.add(target.student());
            parameters.add(target.classId());
        }
        var grants = new HashMap<Target,Grant>();
        sql.query("SELECT student_id,class_id,can_register,can_withdraw FROM rt_permission WHERE (student_id,class_id) IN ("
                + String.join(",", Collections.nCopies(targets.size(), "(?,?)")) + ")", rs -> {
                    grants.put(new Target(rs.getString(1), rs.getLong(2)), new Grant(rs.getBoolean(3), rs.getBoolean(4)));
                }, parameters.toArray());
        require(grants.keySet().equals(targets)); // Missing baseline must retry, not become a denial.
        return grants;
    }

    private void applyBusiness(Reservation r, int cost) {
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
                require(sql.update("UPDATE rt_enrollment SET active=FALSE WHERE enrollment_id=? AND student_id=? AND class_id=? AND active=TRUE",
                        r.enrollmentId(),r.student(),r.teachingClassId()) == 1);
                if (cost != 0) require(sql.update("UPDATE rt_student SET used_credits=used_credits-? WHERE student_id=? AND used_credits>=?",cost,r.student(),cost) == 1);
                if (r.releaseAt() == null) decrementOccupied(r.teachingClassId());
                else sql.update("INSERT INTO rt_release(withdrawal_id,class_id,due_at) VALUES (?,?,?)",r.requestId(),r.teachingClassId(),r.releaseAt());
            }
            case "WAITLIST" -> {
                sql.update("INSERT INTO rt_waitlist(student_id,round_id,class_id,join_id) VALUES (?,?,?,?)",
                        r.student(),r.roundId(),r.teachingClassId(),r.enrollmentId());
            }
            case "CANCEL_WAITLIST" -> require(sql.update("DELETE FROM rt_waitlist WHERE student_id=? AND round_id=? AND class_id=? AND join_id=?",
                    r.student(),r.roundId(),r.teachingClassId(),r.enrollmentId()) == 1);
            default -> throw new IllegalArgumentException("Unknown operation");
        }
    }

    private void checkRegistrationRules(Reservation r) {
        Boolean conflict = sql.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM rt_enrollment WHERE student_id=? AND class_id=? AND active=TRUE)
                    OR EXISTS(SELECT 1 FROM rt_waitlist WHERE student_id=? AND round_id=? AND class_id=?)
                    OR EXISTS(SELECT 1 FROM rt_enrollment e JOIN rt_class_token owned ON owned.class_id=e.class_id
                        JOIN rt_class_token wanted ON wanted.conflict_token=owned.conflict_token
                        WHERE e.student_id=? AND e.active=TRUE AND wanted.class_id=?)
                """, Boolean.class, r.student(), r.teachingClassId(), r.student(), r.roundId(),
                r.teachingClassId(), r.student(), r.teachingClassId());
        require(Boolean.FALSE.equals(conflict));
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

    List<Decision> toSync(int limit) {
        return decisions("SELECT event_json,rejected FROM rt_event WHERE redis_synced=FALSE AND sync_after<=? ORDER BY sync_after,committed_at,event_id LIMIT ?",
                System.currentTimeMillis(),limit);
    }

    void syncDoneBatch(List<String> ids) {
        sql.update("UPDATE rt_event SET redis_synced=TRUE WHERE event_id IN ("
                + placeholders(ids.size()) + ")", ids.toArray());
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

    record Repair(String key, RealtimeEvent event, boolean rejectRequested) {}

    List<Repair> pendingRepairs(long now,int limit) {
        return sql.query("SELECT repair_key,event_json,reason FROM rt_repair WHERE reason IN ('DELIVERY','REJECT_REQUESTED') AND resolved=FALSE AND retry_after<=? ORDER BY retry_after,repair_key LIMIT ?",
                (rs,i) -> new Repair(rs.getString(1),decode(rs.getString(2)),"REJECT_REQUESTED".equals(rs.getString(3))),now,limit);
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
