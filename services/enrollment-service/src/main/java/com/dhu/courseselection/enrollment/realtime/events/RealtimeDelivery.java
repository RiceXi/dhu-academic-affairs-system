package com.dhu.courseselection.enrollment.realtime.events;

import com.dhu.courseselection.enrollment.realtime.RealtimeException;
import com.dhu.courseselection.enrollment.realtime.RealtimeLedger;
import com.dhu.courseselection.enrollment.realtime.Reservation;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.springframework.kafka.listener.BatchListenerFailedException;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Service
@ConditionalOnProperty(name = "enrollment.realtime.enabled", havingValue = "true")
public class RealtimeDelivery {
    private static final Logger log = LoggerFactory.getLogger(RealtimeDelivery.class);
    private static final int BATCH = 100;
    private static final int WRITE_BATCH = 32;
    private final DeliveryStore store;
    private final RealtimeLedger redis;
    private final KafkaTemplate<Object,Object> producer;
    private final String topic;
    private final long ackTimeout;
    private long classCursor;

    RealtimeDelivery(DeliveryStore store,RealtimeLedger redis,KafkaTemplate<Object,Object> producer,
            @Value("${enrollment.realtime.topic:enrollment.realtime.v1}") String topic,
            @Value("${enrollment.realtime.ack-timeout-ms:3000}") long ackTimeout) {
        this.store = store;
        this.redis = redis;
        this.producer = producer;
        this.topic = topic;
        this.ackTimeout = ackTimeout;
    }

    public void publish(Reservation reservation) {
        var event = RealtimeEvent.from(reservation);
        try {
            producer.send(topic,event.aggregateId(),store.encode(event)).get(ackTimeout,TimeUnit.MILLISECONDS);
            redis.published(reservation);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new RealtimeException("UNAVAILABLE");
        } catch (Exception unknownResult) {
            // The producer may still succeed. Preserve the reservation and its original ID for replay.
            throw new RealtimeException("UNAVAILABLE");
        }
    }

    public Reservation find(String student,String requestId) {
        try {
            return store.find(student,requestId);
        } catch (org.springframework.dao.DataAccessException ex) {
            throw new RealtimeException("UNAVAILABLE");
        }
    }

    @KafkaListener(topics = "${enrollment.realtime.topic:enrollment.realtime.v1}",
            groupId = "${enrollment.realtime.group:enrollment.realtime.writer.v1}",
            concurrency = "${enrollment.realtime.concurrency:3}",containerFactory = "realtimeConsumer")
    void consumeBatch(List<ConsumerRecord<Object,Object>> records) {
        // Bound transaction size independently of Kafka's poll size. Only durable prefixes may be skipped.
        for (int start = 0; start < records.size(); start += WRITE_BATCH) {
            int end = Math.min(start + WRITE_BATCH, records.size());
            if (end - start > 1) {
                try {
                    var events = records.subList(start,end).stream()
                            .map(record -> store.decode((String) record.value())).toList();
                    syncBatch(store.applyBatch(events));
                    continue;
                } catch (RuntimeException retryIndividually) {
                    // A duplicate, rollback or ambiguous commit is resolved by the existing event-ID fence.
                }
            }
            for (int i = start; i < end; i++) {
                try {
                    consume((String) records.get(i).value());
                } catch (RuntimeException failure) {
                    // Index is relative to the original poll, never the chunk. Keep payloads out of logs.
                    throw new BatchListenerFailedException("Enrollment delivery requires retry", i);
                }
            }
        }
    }

    private void syncBatch(List<DeliveryStore.Decision> decisions) {
        if (decisions.stream().noneMatch(DeliveryStore.Decision::rejected)) {
            var reservations = decisions.stream().map(d -> d.event().payload()).toList();
            if (redis.confirmBatch(reservations)) {
                store.syncDoneBatch(reservations.stream().map(Reservation::requestId).toList());
                return;
            }
        }
        // Redis may have applied only a prefix. Repeating the Lua transition is idempotent.
        decisions.forEach(this::sync);
    }

    void consume(String json) {
        var event = store.decode(json);
        try {
            sync(store.apply(event));
        } catch (RuntimeException unavailable) {
            // The container may log retry failures. Do not propagate SQL diagnostics containing student identifiers.
            throw new IllegalStateException("Enrollment delivery requires retry");
        }
    }

    private void sync(DeliveryStore.Decision decision) {
        RealtimeEvent event = decision.event();
        try {
            if (decision.rejected()) redis.rejected(event.payload());
            else redis.confirmed(event.payload());
        } catch (RuntimeException unavailable) {
            store.syncLater(event.eventId(),System.currentTimeMillis()+5000);
            return;
        }
        store.syncDone(event.eventId());
    }

    @KafkaListener(topics = "${enrollment.realtime.topic:enrollment.realtime.v1}.DLT",
            groupId = "${enrollment.realtime.group:enrollment.realtime.writer.v1}.repairs",
            containerFactory = "realtimeRepairConsumer")
    void deadLetter(ConsumerRecord<?,String> record) {
        RealtimeEvent event = null;
        try {
            event = store.decode(record.value());
        } catch (IllegalArgumentException malformed) {
            // Store the durable broker coordinate, not arbitrary untrusted payloads or exception text.
        }
        store.recordDeadLetter(record.topic() + ":" + record.partition() + ":" + record.offset(),event);
        log.warn("Enrollment dead letter archived at partition {} offset {}",record.partition(),record.offset());
    }

    @Scheduled(fixedDelayString = "${enrollment.realtime.retry-ms:1500}")
    void republish() {
        for (var event : redis.pending(BATCH)) {
            try {
                publish(event);
            } catch (RealtimeException unavailable) {
                break;
            }
        }
    }

    @Scheduled(fixedDelayString = "${enrollment.realtime.retry-ms:1500}")
    void reconcileCommitted() {
        for (var event : store.toSync(BATCH)) sync(event);
        for (var event : store.releaseDue(System.currentTimeMillis(),BATCH)) {
            try {
                redis.releaseCommitted(event.payload());
            } catch (RuntimeException unavailable) {
                store.releaseLater(event.eventId(),System.currentTimeMillis()+5000);
                continue;
            }
            store.releaseSynced(event.eventId());
        }
    }

    @Scheduled(fixedDelayString = "${enrollment.realtime.reconcile-ms:10000}")
    void repair() {
        long now = System.currentTimeMillis();
        for (var item : store.pendingRepairs(now,BATCH)) {
            try {
                store.decide(item.event(),item.rejectRequested());
            } catch (RuntimeException unresolved) {
                store.deferRepair(item.key(),now+60000);
                continue;
            }
            store.resolve(item.key());
        }
        classCursor = store.reconcile(classCursor,BATCH,redis);
    }
}
