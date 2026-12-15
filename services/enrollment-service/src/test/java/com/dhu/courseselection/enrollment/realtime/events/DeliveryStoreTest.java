package com.dhu.courseselection.enrollment.realtime.events;

import static org.assertj.core.api.Assertions.*;

import com.dhu.courseselection.enrollment.realtime.Reservation;
import java.util.List;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.kafka.listener.BatchListenerFailedException;
import org.springframework.kafka.listener.ContainerProperties;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CompletableFuture;
import org.springframework.kafka.core.KafkaTemplate;
import com.dhu.courseselection.enrollment.realtime.RealtimeException;
import com.dhu.courseselection.enrollment.realtime.RealtimeLedger;
import static org.mockito.Mockito.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import com.fasterxml.jackson.databind.ObjectMapper;

class DeliveryStoreTest {
    JdbcTemplate sql;
    DeliveryStore store;

    @BeforeEach
    void createIsolatedSchema() {
        var source = new DriverManagerDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        DeliveryStore.migrate(source);
        store = new DeliveryStore(source, new ObjectMapper());
        sql = new JdbcTemplate(source);
        sql.update("INSERT INTO rt_class(round_id,class_id,capacity,occupied,credit_cost) VALUES (1,7,1,0,5)");
        sql.update("INSERT INTO rt_student(student_id,max_credits,used_credits) VALUES ('S1',8,0),('S2',8,0)");
        sql.update("INSERT INTO rt_permission(student_id,class_id,can_register,can_withdraw) VALUES ('S1',7,TRUE,TRUE),('S2',7,TRUE,TRUE)");
    }

    RealtimeEvent event(String id,String student,String operation,String enrollmentId,Long releaseAt) {
        String target = "WITHDRAW".equals(operation) ? enrollmentId : "7";
        return RealtimeEvent.from(new Reservation(id,student,operation,1,target,7,enrollmentId,"PENDING",releaseAt));
    }

    int occupied() { return sql.queryForObject("SELECT occupied FROM rt_class WHERE class_id=7", Integer.class); }

    private ConsumerRecord<Object,Object> record(long offset, String json) {
        return new ConsumerRecord<>("events", 0, offset, "7", json);
    }

    @Test
    void independentStudentsShareBusinessWritesWithoutLosingSeatsOrCredits() {
        sql.update("UPDATE rt_class SET capacity=2");
        sql.execute("SET QUERY_STATISTICS TRUE");
        var first = event("a","S1","REGISTER","a",null);
        var second = event("b","S2","REGISTER","b",null);
        store.applyBatch(List.of(first,second));
        assertThat(occupied()).isEqualTo(2);
        assertThat(sql.queryForObject("SELECT SUM(used_credits) FROM rt_student",Integer.class)).isEqualTo(10);
        var drops = List.of(event("da","S1","WITHDRAW","a",null), event("db","S2","WITHDRAW","b",null));
        store.applyBatch(drops);
        store.applyBatch(drops);
        assertThat(occupied()).isZero();
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM rt_enrollment WHERE active",Integer.class)).isZero();
        assertThat(sql.queryForObject("SELECT SUM(used_credits) FROM rt_student",Integer.class)).isZero();
        assertThat(sql.queryForObject("""
                SELECT SUM(EXECUTION_COUNT) FROM INFORMATION_SCHEMA.QUERY_STATISTICS
                WHERE SQL_STATEMENT LIKE 'UPDATE rt_class %' OR SQL_STATEMENT LIKE 'UPDATE rt_student %'
                   OR SQL_STATEMENT LIKE 'INSERT INTO rt_enrollment%' OR SQL_STATEMENT LIKE 'UPDATE rt_enrollment %'
                """, Integer.class)).isEqualTo(6);
    }

    @Test
    void independentWritesRollBackOnInsufficientSeatsCreditsOrWrongOwner() {
        var adds = List.of(event("a","S1","REGISTER","a",null),event("b","S2","REGISTER","b",null));
        assertThatThrownBy(() -> store.applyBatch(adds)).isInstanceOf(IllegalStateException.class);
        assertThat(occupied()).isZero();
        sql.update("UPDATE rt_class SET capacity=2");
        sql.update("UPDATE rt_student SET max_credits=4 WHERE student_id='S2'");
        assertThatThrownBy(() -> store.applyBatch(adds)).isInstanceOf(IllegalStateException.class);
        assertThat(occupied()).isZero();
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM rt_event",Integer.class)).isZero();
        sql.update("UPDATE rt_student SET max_credits=5");
        store.applyBatch(adds);
        var swapped = List.of(event("da","S1","WITHDRAW","b",null), event("db","S2","WITHDRAW","a",null));
        assertThatThrownBy(() -> store.applyBatch(swapped)).isInstanceOf(IllegalStateException.class);
        assertThat(occupied()).isEqualTo(2);
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM rt_enrollment WHERE active",Integer.class)).isEqualTo(2);
        assertThat(sql.queryForObject("SELECT SUM(used_credits) FROM rt_student",Integer.class)).isEqualTo(10);
    }

    @Test
    void registrationChecksExactPairsAndAppliesDifferentCreditCosts() {
        sql.update("INSERT INTO rt_class(round_id,class_id,capacity,occupied,credit_cost) VALUES (1,8,2,1,2)");
        sql.update("INSERT INTO rt_enrollment VALUES ('old','S1',1,8,TRUE)");
        sql.update("UPDATE rt_student SET used_credits=2 WHERE student_id='S1'");
        sql.update("INSERT INTO rt_permission VALUES ('S2',8,TRUE,TRUE)");
        sql.update("INSERT INTO rt_class_token VALUES (8,'X'),(7,'Y')");
        var first = event("a","S1","REGISTER","a",null);
        var second = RealtimeEvent.from(new Reservation("b","S2","REGISTER",1,"8",8,"b","PENDING",null));
        store.applyBatch(List.of(first,second));
        assertThat(sql.queryForList("SELECT used_credits FROM rt_student ORDER BY student_id",Integer.class))
                .containsExactly(7,2);
        assertThat(sql.queryForList("SELECT occupied FROM rt_class ORDER BY class_id",Integer.class))
                .containsExactly(1,2);
    }

    @Test
    void oneConflictAbortsTheWholeRegistrationBatch() {
        sql.update("UPDATE rt_student SET max_credits=12"); // Duplicate detection must not depend on the credit cap.
        sql.update("UPDATE rt_class SET capacity=3");
        sql.update("INSERT INTO rt_class(round_id,class_id,capacity,occupied) VALUES (1,8,1,1)");
        sql.update("INSERT INTO rt_class_token VALUES (8,'X'),(7,'X')");
        sql.update("INSERT INTO rt_enrollment VALUES ('old','S2',1,8,TRUE)");
        var adds = List.of(event("a","S1","REGISTER","a",null), event("b","S2","REGISTER","b",null));
        assertThatThrownBy(() -> store.applyBatch(adds)).isInstanceOf(IllegalStateException.class);
        sql.update("DELETE FROM rt_class_token");
        store.apply(event("wait","S2","WAITLIST","wait",null));
        assertThatThrownBy(() -> store.applyBatch(adds)).isInstanceOf(IllegalStateException.class);
        assertThat(occupied()).isZero();
        assertThat(store.find("S1","a")).isNull();
        sql.update("DELETE FROM rt_waitlist");
        store.apply(adds.getLast());
        var duplicate = event("again","S2","REGISTER","again",null);
        assertThatThrownBy(() -> store.applyBatch(List.of(adds.getFirst(),duplicate))).isInstanceOf(IllegalStateException.class);
        assertThat(occupied()).isOne();
    }

    @Test
    void writerBatchesOffsetsButDeadLetterRepairStillCommitsOneRecordAtATime() {
        var config = new DeliveryConfiguration();
        var writer = config.realtimeConsumer(mock(org.springframework.kafka.core.ConsumerFactory.class), null, "events");
        var repair = config.realtimeRepairConsumer(mock(org.springframework.kafka.core.ConsumerFactory.class));
        assertThat(writer.getContainerProperties().getAckMode()).isEqualTo(ContainerProperties.AckMode.BATCH);
        assertThat(repair.getContainerProperties().getAckMode()).isEqualTo(ContainerProperties.AckMode.RECORD);
    }

    @Test
    void failedChunkRollsBackThenOnlyTheGoodPrefixCommitsBeforeTheFailedOffset() {
        var ledger = mock(RealtimeLedger.class);
        var delivery = new RealtimeDelivery(store,ledger,null,"events",10);
        var first = event("a","S1","REGISTER","a",null);
        var bad = event("b","S2","REGISTER","b",null);
        var last = event("c","S1","WITHDRAW","a",null);
        assertThatThrownBy(() -> store.applyBatch(List.of(first,bad,last))).isInstanceOf(IllegalStateException.class);
        assertThat(occupied()).isZero();
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM rt_event",Integer.class)).isZero();
        var batch = List.of(record(11,store.encode(first)),record(12,store.encode(bad)),record(13,store.encode(last)));
        assertThatThrownBy(() -> delivery.consumeBatch(batch)).isInstanceOfSatisfying(
                BatchListenerFailedException.class, error -> assertThat(error.getIndex()).isOne());
        assertThat(occupied()).isOne();
        assertThat(store.find("S1","c")).isNull();
        verify(ledger).confirmed(first.payload());
        verify(ledger,never()).confirmed(last.payload());
        delivery.consumeBatch(List.of(batch.getLast()));
        assertThat(occupied()).isZero();
    }

    @Test
    void committedBatchCanReplayAndPartialRedisFailureRemainsRepairable() {
        var ledger = mock(RealtimeLedger.class);
        var delivery = new RealtimeDelivery(store,ledger,null,"events",10);
        var first = event("a","S1","REGISTER","a",null);
        var second = event("b","S2","REGISTER","b",null);
        sql.update("UPDATE rt_class SET capacity=2");
        doThrow(new RealtimeException("UNAVAILABLE")).when(ledger).confirmed(second.payload());
        var records = List.of(record(19,store.encode(first)),record(20,store.encode(second)));
        delivery.consumeBatch(records);
        verify(ledger).confirmBatch(List.of(first.payload(),second.payload()));
        assertThat(occupied()).isEqualTo(2);
        assertThat(sql.queryForList("SELECT event_id FROM rt_event WHERE redis_synced=FALSE",String.class))
                .containsExactly("b");
        doNothing().when(ledger).confirmed(second.payload());
        delivery.consumeBatch(records);
        assertThat(occupied()).isEqualTo(2);
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM rt_event WHERE redis_synced=TRUE",Integer.class)).isEqualTo(2);
        assertThat(sql.queryForObject("SELECT SUM(used_credits) FROM rt_student",Integer.class)).isEqualTo(10);
    }

    @Test
    void malformedRecordReportsItsPollIndexAndKeepsTheTailForReplay() {
        var ledger = mock(RealtimeLedger.class);
        var delivery = new RealtimeDelivery(store,ledger,null,"events",10);
        var first = event("a","S1","REGISTER","a",null);
        var last = event("c","S1","WITHDRAW","a",null);
        var batch = List.of(record(1,store.encode(first)),record(2,"{}"),record(3,store.encode(last)));
        assertThatThrownBy(() -> delivery.consumeBatch(batch)).isInstanceOfSatisfying(
                BatchListenerFailedException.class, error -> assertThat(error.getIndex()).isOne());
        assertThat(occupied()).isOne();
        assertThat(store.find("S1","c")).isNull();
    }

    @Test
    void pipelineSuccessMarksOnlyItsCommittedIdsAndDoesNotRetryThem() {
        var ledger = mock(RealtimeLedger.class);
        var delivery = new RealtimeDelivery(store,ledger,null,"events",10);
        var first = event("a","S1","REGISTER","a",null);
        var second = event("b","S2","REGISTER","b",null);
        sql.update("UPDATE rt_class SET capacity=2");
        when(ledger.confirmBatch(List.of(first.payload(),second.payload()))).thenAnswer(invocation -> {
            assertThat(occupied()).isEqualTo(2);
            assertThat(store.toSync(10)).hasSize(2);
            return true;
        });
        delivery.consumeBatch(List.of(record(1,store.encode(first)),record(2,store.encode(second))));
        verify(ledger,never()).confirmed(any());
        assertThat(store.toSync(10)).isEmpty();
    }

    @Test
    void laterChunkFailureReportsAbsoluteIndexAndRedeliveryKeepsOriginalDecision() {
        var ledger = mock(RealtimeLedger.class);
        var delivery = new RealtimeDelivery(store,ledger,null,"events",10);
        var records = new java.util.ArrayList<ConsumerRecord<Object,Object>>();
        for (int i = 0; i < 16; i++) {
            var enroll = event("r"+i,"S1","REGISTER","r"+i,null);
            var drop = event("d"+i,"S1","WITHDRAW","r"+i,null);
            records.add(record(100 + i * 2, store.encode(enroll)));
            records.add(record(101 + i * 2, store.encode(drop)));
        }
        records.add(record(132,store.encode(event("next","S1","REGISTER","next",null))));
        records.add(record(133,store.encode(event("next","S2","REGISTER","next",null))));
        records.add(record(134,store.encode(event("tail","S1","WITHDRAW","next",null))));
        assertThatThrownBy(() -> delivery.consumeBatch(records)).isInstanceOfSatisfying(
                BatchListenerFailedException.class, error -> assertThat(error.getIndex()).isEqualTo(33));
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM rt_event",Integer.class)).isEqualTo(33);
        assertThat(occupied()).isOne();
        assertThat(store.find("S1","next").status()).isEqualTo("CONFIRMED");
        assertThat(store.find("S2","next")).isNull();
        assertThat(store.find("S1","tail")).isNull();
    }

    @Test
    void mixedPolicyDecisionsUseSeparateRedisTransitionsAndWaitlistStillBlocksRegistration() {
        var ledger = mock(RealtimeLedger.class);
        var delivery = new RealtimeDelivery(store,ledger,null,"events",10);
        var denied = event("denied","S1","REGISTER","denied",null);
        var allowed = event("allowed","S2","REGISTER","allowed",null);
        sql.update("UPDATE rt_permission SET can_register=FALSE WHERE student_id='S1'");
        delivery.consumeBatch(List.of(record(4,store.encode(denied)),record(5,store.encode(allowed))));
        verify(ledger,never()).confirmBatch(anyList());
        verify(ledger).rejected(denied.payload());
        verify(ledger).confirmed(allowed.payload());
        assertThat(store.toSync(10)).isEmpty();
        assertThat(occupied()).isOne();
        sql.update("UPDATE rt_permission SET can_register=TRUE");
        sql.update("UPDATE rt_class SET capacity=2");
        store.apply(event("join","S1","WAITLIST","join",null));
        assertThatThrownBy(() -> store.apply(event("blocked","S1","REGISTER","blocked",null)))
                .isInstanceOf(IllegalStateException.class);
        assertThat(occupied()).isOne();
    }

    @Test
    void batchReusesCommittedAndInFlightDecisionsInInputOrder() {
        var first = event("first","S1","REGISTER","first",null);
        var second = event("drop","S1","WITHDRAW","first",null);
        var enrol = event("next","S2","REGISTER","next",null);
        var committed = store.apply(first);
        var replay = new RealtimeEvent(first.eventId(),first.eventType(),1,"2030-01-01T00:00:00Z",
                "new-trace",first.aggregateId(),first.payload());

        var decisions = store.applyBatch(List.of(replay,second,second,enrol,replay));
        assertThat(decisions).containsExactly(committed,new DeliveryStore.Decision(second,false),
                new DeliveryStore.Decision(second,false),new DeliveryStore.Decision(enrol,false),committed);
        assertThat(store.applyBatch(List.of(enrol,second))).containsExactly(decisions.get(3),decisions.get(1));
        assertThat(occupied()).isOne();
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM rt_event",Integer.class)).isEqualTo(3);
        assertThat(sql.queryForList("SELECT used_credits FROM rt_student ORDER BY student_id",Integer.class))
                .containsExactly(0,5);
    }

    @Test
    void batchPreservesOperatorDenialAndRejectsConflictingPayloadsWithoutCommittingNewRows() {
        var original = event("blocked","S1","REGISTER","blocked",null);
        var conflict = event("blocked","S2","REGISTER","blocked",null);
        var valid = event("valid","S2","REGISTER","valid",null);
        assertThatThrownBy(() -> store.applyBatch(List.of(original,conflict)))
                .isInstanceOf(IllegalStateException.class);
        var denial = store.decide(original,true);
        assertThatThrownBy(() -> store.applyBatch(List.of(valid,conflict)))
                .isInstanceOf(IllegalStateException.class);
        assertThat(store.find("S2","valid")).isNull();
        assertThat(occupied()).isZero();
        assertThat(store.applyBatch(List.of(original,valid))).containsExactly(
                denial,new DeliveryStore.Decision(valid,false));
        assertThat(occupied()).isOne();
    }

    @Test
    void permissionsAndCostsStayBoundToEachStudentAndClassInABatch() {
        sql.update("INSERT INTO rt_class(round_id,class_id,capacity,occupied,credit_cost) VALUES (1,8,1,0,2)");
        sql.update("INSERT INTO rt_permission(student_id,class_id,can_register,can_withdraw) VALUES ('S1',8,TRUE,FALSE)");
        sql.update("UPDATE rt_permission SET can_register=FALSE WHERE student_id='S1' AND class_id=7");
        var one = event("a","S1","REGISTER","a",null);
        var two = event("b","S2","REGISTER","b",null);
        var three = RealtimeEvent.from(new Reservation("c","S1","REGISTER",1,"8",8,"c","PENDING",null));
        var missing = RealtimeEvent.from(new Reservation("d","S2","REGISTER",1,"8",8,"d","PENDING",null));
        assertThatThrownBy(() -> store.applyBatch(List.of(two,missing))).isInstanceOf(IllegalStateException.class);
        assertThat(occupied()).isZero();
        assertThat(store.applyBatch(List.of(three,one,two))).extracting(DeliveryStore.Decision::rejected)
                .containsExactly(false,true,false);
        assertThat(sql.queryForList("SELECT used_credits FROM rt_student ORDER BY student_id",Integer.class))
                .containsExactly(2,5);
    }

    @Test
    void redeliveryAfterCommitDoesNotRepeatWritesAndRequestIsOwnerScoped() {
        var original = event("A","S1","REGISTER","A",null);
        store.apply(original);
        var replay = new RealtimeEvent(original.eventId(),original.eventType(),1,"2030-01-01T00:00:00Z",
                "new-http-trace",original.aggregateId(),original.payload());
        assertThat(store.apply(replay).event()).isEqualTo(original);
        assertThatThrownBy(() -> store.apply(event("A","S2","REGISTER","A",null)))
                .isInstanceOf(IllegalStateException.class);
        assertThat(occupied()).isEqualTo(1);
        assertThat(sql.queryForObject("SELECT used_credits FROM rt_student WHERE student_id='S1'",Integer.class)).isEqualTo(5);
        assertThat(store.find("S1","A").status()).isEqualTo("CONFIRMED");
        assertThat(store.find("S2","A")).isNull();
        assertThat(store.toSync(10)).hasSize(1);
    }

    @Test
    void explicitDenialIsDurableAndRetriedWithoutReleasingTwice() {
        var redis = mock(RealtimeLedger.class);
        var delivery = new RealtimeDelivery(store,redis,null,"events",10);
        var denied = event("denied","S1","REGISTER","denied",null);
        sql.update("UPDATE rt_permission SET can_register=FALSE WHERE student_id='S1' AND class_id=7");
        doThrow(new RealtimeException("UNAVAILABLE")).doNothing().when(redis).rejected(denied.payload());
        delivery.consume(store.encode(denied));
        assertThat(store.find("S1","denied").status()).isEqualTo("REJECTED");
        assertThat(store.find("S2","denied")).isNull();
        assertThat(occupied()).isZero();
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM rt_enrollment",Integer.class)).isZero();
        assertThat(sql.queryForObject("SELECT redis_synced FROM rt_event",Boolean.class)).isFalse();
        sql.update("UPDATE rt_event SET sync_after=0");
        delivery.reconcileCommitted();
        assertThat(store.toSync(10)).isEmpty();
        sql.update("UPDATE rt_permission SET can_register=TRUE WHERE student_id='S1' AND class_id=7");
        delivery.consume(store.encode(RealtimeEvent.from(denied.payload())));
        verify(redis,times(3)).rejected(denied.payload());
        verify(redis,never()).confirmed(any());
        assertThat(occupied()).isZero();
    }

    @Test
    void simultaneousRedeliveryAndTerminalRejectionAgreeOnOneSqlDecision() throws Exception {
        var original = event("race","S1","REGISTER","race",null);
        var gate = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var apply = pool.submit(() -> { gate.await(); return store.apply(original); });
            var reject = pool.submit(() -> { gate.await(); return store.decide(original,true); });
            gate.countDown();
            var winner = apply.get(5,TimeUnit.SECONDS);
            assertThat(reject.get(5,TimeUnit.SECONDS)).isEqualTo(winner);
            assertThat(occupied()).isEqualTo(winner.rejected() ? 0 : 1);
            assertThat(store.toSync(10)).containsExactly(winner);
        }
    }

    @Test
    void approvedDeadLetterRejectionCannotUndoACommitAndBlocksLateDelivery() {
        var redis = mock(RealtimeLedger.class);
        var delivery = new RealtimeDelivery(store,redis,null,"events",10);
        var winner = event("winner","S1","REGISTER","winner",null);
        var denied = event("decline","S2","REGISTER","decline",null);
        store.apply(winner);
        store.recordDeadLetter("dlt:0:1",winner);
        store.recordDeadLetter("dlt:0:2",denied);
        sql.update("UPDATE rt_repair SET reason='REJECT_REQUESTED'");
        delivery.repair();
        assertThat(store.apply(denied).rejected()).isTrue();
        assertThat(store.find("S1","winner").status()).isEqualTo("CONFIRMED");
        assertThat(store.find("S2","decline").status()).isEqualTo("REJECTED");
        assertThat(occupied()).isOne();
        delivery.reconcileCommitted();
        verify(redis).confirmed(winner.payload());
        verify(redis).rejected(denied.payload());
    }

    @Test
    void overCapacityRollsBackRequestAndStudentAccounting() {
        store.apply(event("A","S1","REGISTER","A",null));
        var conflict = event("B","S2","REGISTER","B",null);
        assertThatThrownBy(() -> store.apply(conflict)).isInstanceOf(IllegalStateException.class);
        assertThat(occupied()).isEqualTo(1);
        assertThat(store.find("S2","B")).isNull();
        assertThat(sql.queryForObject("SELECT used_credits FROM rt_student WHERE student_id='S2'",Integer.class)).isZero();
    }

    @Test
    void delayedReleaseSurvivesReplayAndDoesNotFreeTheSeatEarly() {
        store.apply(event("A","S1","REGISTER","A",null));
        var withdrawal = event("B","S1","WITHDRAW","A",9000L);
        store.apply(withdrawal);
        store.apply(withdrawal);
        assertThat(store.releaseDue(8999,20)).isEmpty();
        assertThat(occupied()).isEqualTo(1);
        assertThat(store.releaseDue(9000,20)).hasSize(1);
        assertThat(store.releaseDue(9001,20)).hasSize(1);
        assertThat(occupied()).isZero();
        store.releaseSynced("B");
        assertThat(store.releaseDue(9002,20)).isEmpty();
    }

    @Test
    void twoClassesWithConflictingSlotsCannotBothCommitForOneStudent() throws Exception {
        sql.update("INSERT INTO rt_class(round_id,class_id,capacity,occupied) VALUES (1,8,1,0)");
        sql.update("INSERT INTO rt_permission(student_id,class_id,can_register,can_withdraw) VALUES ('S1',8,TRUE,TRUE)");
        sql.update("INSERT INTO rt_class_token(class_id,conflict_token) VALUES (7,'slot-a'),(8,'slot-a')");
        var one = event("A","S1","REGISTER","A",null);
        var two = RealtimeEvent.from(new Reservation("B","S1","REGISTER",1,"8",8,"B","PENDING",null));
        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> tryApply(one,start));
            var second = pool.submit(() -> tryApply(two,start));
            start.countDown();
            assertThat(first.get(5,TimeUnit.SECONDS) + second.get(5,TimeUnit.SECONDS)).isOne();
        }
        assertThat(sql.queryForObject("SELECT SUM(occupied) FROM rt_class",Integer.class)).isOne();
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM rt_event",Integer.class)).isOne();
    }

    private int tryApply(RealtimeEvent e,CountDownLatch start) throws InterruptedException {
        start.await();
        try {
            store.apply(e);
            return 1;
        } catch (IllegalStateException conflict) {
            return 0;
        }
    }

    @Test
    void capacityRepairRequiresDurableAgreementAndGuardedRedisCas() {
        var redis = mock(RealtimeLedger.class);
        when(redis.idleAvailability(1,7)).thenReturn(0);
        store.reconcile(0,10,redis);
        assertThat(sql.queryForObject("SELECT resolved FROM rt_repair WHERE repair_key='class:7'",Boolean.class)).isFalse();
        when(redis.repairIdleAvailability(1,7,0,1)).thenReturn(true);
        store.reconcile(0,10,redis);
        assertThat(sql.queryForObject("SELECT resolved FROM rt_repair WHERE repair_key='class:7'",Boolean.class)).isTrue();
        clearInvocations(redis);
        sql.update("UPDATE rt_class SET occupied=1 WHERE class_id=7");
        store.reconcile(0,10,redis);
        verify(redis,never()).repairIdleAvailability(anyLong(),anyLong(),anyInt(),anyInt());
        assertThat(sql.queryForObject("SELECT resolved FROM rt_repair WHERE repair_key='class:7'",Boolean.class)).isFalse();
    }

    @Test
    void lateCancellationCannotRemoveReplacementWaitlistEntry() {
        store.apply(event("A","S1","WAITLIST","A",null));
        store.apply(event("B","S1","CANCEL_WAITLIST","A",null));
        store.apply(event("C","S1","WAITLIST","C",null));
        store.apply(event("B","S1","CANCEL_WAITLIST","A",null));
        assertThatThrownBy(() -> store.apply(event("D","S1","CANCEL_WAITLIST","A",null))).isInstanceOf(IllegalStateException.class);
        assertThat(sql.queryForObject("SELECT join_id FROM rt_waitlist",String.class)).isEqualTo("C");
        assertThat(occupied()).isZero();
    }

    @Test
    @SuppressWarnings("unchecked")
    void ambiguousBrokerAckRetainsTheIdenticalEventForRedisOutboxRetry() {
        var redis = mock(RealtimeLedger.class);
        KafkaTemplate<Object,Object> kafka = mock(KafkaTemplate.class);
        var delivery = new RealtimeDelivery(store,redis,kafka,"events",10);
        var reservation = event("A","S1","REGISTER","A",null).payload();
        when(kafka.send(eq("events"),eq("7"),anyString()))
                .thenReturn(new CompletableFuture<>(),CompletableFuture.completedFuture(null));
        assertThatThrownBy(() -> delivery.publish(reservation)).isInstanceOf(RealtimeException.class);
        verify(redis,never()).published(any());
        when(redis.pending(100)).thenReturn(java.util.List.of(reservation));
        delivery.republish();
        var messages = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(kafka,times(2)).send(eq("events"),eq("7"),messages.capture());
        assertThat(messages.getAllValues()).allSatisfy(json ->
                assertThat(store.decode(json).payload()).isEqualTo(reservation));
        verify(redis).published(reservation);
        assertThat(occupied()).isZero();
    }
}
