package com.dhu.courseselection.enrollment.realtime.events;

import static org.assertj.core.api.Assertions.*;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.*;

import com.dhu.courseselection.enrollment.realtime.RealtimeLedger;
import com.dhu.courseselection.enrollment.realtime.Reservation;
import com.zaxxer.hikari.HikariDataSource;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/** Run against a disposable MySQL schema and broker. Redis is the injected failure boundary. */
@SpringBootTest(properties = {"enrollment.realtime.enabled=true","enrollment.realtime.concurrency=1",
        "enrollment.realtime.retry-ms=3600000","enrollment.realtime.reconcile-ms=3600000"})
@EnabledIfEnvironmentVariable(named = "T16_TEST_MYSQL_URL",matches = ".+")
class DeliveryBrokerIntegrationTest {
    static final String TOPIC = "enrollment.t16.test." + UUID.randomUUID();
    static final String BROKER = System.getenv("T16_TEST_BROKER");
    @Autowired RealtimeDelivery delivery;
    @Autowired DeliveryStore store;
    @Autowired HikariDataSource source;
    @Autowired KafkaTemplate<Object,Object> producer;
    @MockitoBean RealtimeLedger redis;

    @DynamicPropertySource
    static void externalServices(DynamicPropertyRegistry properties) throws Exception {
        try (var admin = Admin.create(Map.of("bootstrap.servers",BROKER))) {
            admin.createTopics(List.of(new NewTopic(TOPIC,1,(short)1),new NewTopic(TOPIC + ".DLT",1,(short)1)))
                    .all().get(20,TimeUnit.SECONDS);
        }
        properties.add("spring.kafka.bootstrap-servers",() -> BROKER);
        properties.add("JWT_SECRET",() -> UUID.randomUUID().toString() + UUID.randomUUID());
        properties.add("enrollment.realtime.topic",() -> TOPIC);
        properties.add("enrollment.realtime.group",() -> TOPIC + ".group");
        properties.add("enrollment.realtime.jdbc-url",() -> System.getenv("T16_TEST_MYSQL_URL"));
        properties.add("enrollment.realtime.username",() -> System.getenv("T16_TEST_MYSQL_USER"));
        properties.add("enrollment.realtime.password",() -> System.getenv("T16_TEST_MYSQL_PASSWORD"));
    }

    @Test
    void durableCommitRedisRecoveryAndDltRedrive() throws Exception {
        var sql = new JdbcTemplate(source);
        assertThat(sql.queryForObject("""
                SELECT COLLATION_NAME FROM information_schema.COLUMNS
                WHERE TABLE_SCHEMA=DATABASE() AND TABLE_NAME='rt_student' AND COLUMN_NAME='student_id'
                """,String.class)).isEqualTo("utf8mb4_0900_bin");
        assertThat(sql.queryForObject("""
                SELECT COUNT(*) FROM information_schema.KEY_COLUMN_USAGE WHERE TABLE_SCHEMA=DATABASE()
                AND REFERENCED_TABLE_NAME='rt_student' AND REFERENCED_COLUMN_NAME='student_id'
                AND TABLE_NAME IN ('rt_permission','rt_enrollment','rt_waitlist')
                """,Integer.class)).isEqualTo(3);
        long classId = UUID.randomUUID().getMostSignificantBits() & Long.MAX_VALUE;
        String student = UUID.randomUUID().toString();
        String id = UUID.randomUUID().toString();
        var r = new Reservation(id,student,"REGISTER",1,Long.toString(classId),classId,id,"PENDING",null);
        sql.update("INSERT INTO rt_class(class_id,round_id,capacity,occupied) VALUES (?,1,1,0)",classId);
        sql.update("INSERT INTO rt_student(student_id,max_credits,used_credits) VALUES (?,20,0)",student);
        // Missing permission is deliberate: SQL refuses the event and Kafka retries then archives it.
        delivery.publish(r);
        verify(redis).published(r);
        await().atMost(Duration.ofSeconds(35)).untilAsserted(() ->
                assertThat(delivery.find(student,id)).isNotNull().extracting(Reservation::status).isEqualTo("NEED_RECONCILE"));
        assertThat(sql.queryForObject("SELECT occupied FROM rt_class WHERE class_id=?",Integer.class,classId)).isZero();

        sql.update("INSERT INTO rt_permission(student_id,class_id,can_register,can_withdraw) VALUES (?,?,TRUE,TRUE)",student,classId);
        doThrow(new IllegalStateException("injected Redis outage")).when(redis).confirmed(r);
        delivery.repair();
        assertThat(delivery.find(student,id).status()).isEqualTo("CONFIRMED");
        assertThat(delivery.find("other",id)).isNull();
        delivery.reconcileCommitted();
        assertThat(sql.queryForObject("SELECT redis_synced FROM rt_event WHERE event_id=?",Boolean.class,id)).isFalse();

        doNothing().when(redis).confirmed(r);
        // Kafka redelivery after SQL commit must finish Redis sync without consuming more capacity.
        producer.send(TOPIC,Long.toString(classId),store.encode(RealtimeEvent.from(r))).get(10,TimeUnit.SECONDS);
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() ->
                assertThat(sql.queryForObject("SELECT redis_synced FROM rt_event WHERE event_id=?",Boolean.class,id)).isTrue());
        assertThat(sql.queryForObject("SELECT occupied FROM rt_class WHERE class_id=?",Integer.class,classId)).isOne();
        assertThat(sql.queryForObject("SELECT COUNT(*) FROM rt_enrollment WHERE enrollment_id=?",Integer.class,id)).isOne();

        // An explicit policy denial makes a durable decision even when the same event is sent again.
        sql.update("UPDATE rt_permission SET can_withdraw=FALSE WHERE student_id=? AND class_id=?",student,classId);
        String withdrawalId = UUID.randomUUID().toString();
        var withdrawal = new Reservation(withdrawalId,student,"WITHDRAW",1,id,classId,id,"PENDING",null);
        delivery.publish(withdrawal);
        await().atMost(Duration.ofSeconds(20)).untilAsserted(() -> {
            assertThat(delivery.find(student,withdrawalId)).isNotNull()
                    .extracting(Reservation::status).isEqualTo("REJECTED");
            verify(redis,atLeastOnce()).rejected(withdrawal);
        });
        assertThat(sql.queryForObject("SELECT active FROM rt_enrollment WHERE enrollment_id=?",Boolean.class,id)).isTrue();
    }
}
