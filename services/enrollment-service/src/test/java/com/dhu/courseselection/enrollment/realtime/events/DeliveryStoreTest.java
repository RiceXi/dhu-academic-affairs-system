package com.dhu.courseselection.enrollment.realtime.events;

import static org.assertj.core.api.Assertions.*;

import com.dhu.courseselection.enrollment.realtime.Reservation;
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

    @Test
    void redeliveryAfterCommitDoesNotRepeatWritesAndRequestIsOwnerScoped() {
        var original = event("A","S1","REGISTER","A",null);
        store.apply(original);
        store.apply(original);
        assertThat(occupied()).isEqualTo(1);
        assertThat(sql.queryForObject("SELECT used_credits FROM rt_student WHERE student_id='S1'",Integer.class)).isEqualTo(5);
        assertThat(store.find("S1","A").status()).isEqualTo("CONFIRMED");
        assertThat(store.find("S2","A")).isNull();
        assertThat(store.toSync(10)).hasSize(1);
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
