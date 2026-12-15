package com.dhu.courseselection.enrollment.realtime;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Arrays;
import java.util.Comparator;
import org.springframework.data.redis.connection.ReturnType;
import org.springframework.data.redis.core.RedisCallback;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

/** Single-primary ledger. The script, including its receipt and outbox write, is one Redis command. */
@Component
@ConditionalOnProperty(name = "enrollment.realtime.enabled", havingValue = "true")
public class RedisRealtimeLedger implements RealtimeLedger {
    private static final DefaultRedisScript<String> RESERVE = script("reserve");
    private static final DefaultRedisScript<String> TRANSITION = script("transition");
    private static final DefaultRedisScript<String> READ = script("read");
    private static final DefaultRedisScript<String> REPAIR = script("repair-capacity");
    private static final TypeReference<List<Reservation>> EVENTS = new TypeReference<>() {};
    private static final TypeReference<List<StoredRound>> ROUNDS = new TypeReference<>() {};

    private final StringRedisTemplate redis;
    private final ObjectMapper json;
    private final String backlogLimit;

    public RedisRealtimeLedger(StringRedisTemplate redis, ObjectMapper json,
                              @Value("${enrollment.realtime.max-outstanding:10000}") int maxOutstanding) {
        if (maxOutstanding < 1) throw new IllegalArgumentException("max-outstanding must be positive");
        this.redis = redis;
        this.json = json;
        this.backlogLimit = Integer.toString(maxOutstanding);
    }

    @Override
    public Reservation reserve(String student, String operation, long roundId, String target, String key) {
        String result = run(RESERVE, student, operation, Long.toString(roundId), target, key,
                UUID.randomUUID().toString(), backlogLimit);
        return reservation(result);
    }

    @Override
    public Reservation find(String student, String requestId) {
        return reservation(run(READ, "find", student, requestId));
    }

    @Override
    public List<Reservation> pending(int limit) {
        if (limit < 1) return List.of();
        String result = run(READ, "pending", Integer.toString(Math.min(limit, 1000)));
        if (!result.startsWith("[")) throw new RealtimeException(result);
        try {
            return json.readValue(result, EVENTS);
        } catch (JsonProcessingException ex) {
            throw new RealtimeException("UNAVAILABLE");
        }
    }

    @Override
    public List<RoundWindow> rounds(String termCode, Long teachingClassId) {
        String result = run(READ, "round-directory", termCode, teachingClassId == null ? "" : teachingClassId.toString());
        if (!result.startsWith("[")) throw new RealtimeException(result);
        try {
            return json.readValue(result, ROUNDS).stream()
                    .map(row -> new RoundWindow(Long.parseLong(row.id()), row.phase(),
                            Instant.ofEpochMilli(Long.parseLong(row.opensMs())),
                            Instant.ofEpochMilli(Long.parseLong(row.closesMs()))))
                    .sorted(Comparator.comparing(RoundWindow::opensAt).thenComparingLong(RoundWindow::id))
                    .toList();
        } catch (JsonProcessingException | NumberFormatException ex) {
            throw new RealtimeException("UNAVAILABLE");
        }
    }

    private record StoredRound(String id, String phase, String opensMs, String closesMs) {}

    @Override
    public void published(Reservation event) {
        transition("published", event);
    }

    @Override
    public void confirmed(Reservation event) {
        transition("confirmed", event);
    }

    @Override
    public void rejected(Reservation event) {
        transition("rejected", event);
    }

    @Override
    public void releaseCommitted(Reservation withdrawal) {
        transition("release", withdrawal);
    }

    @Override
    public boolean waiting(String student, long roundId, long teachingClassId) {
        String result = run(READ, "waiting", Long.toString(roundId), Long.toString(teachingClassId), student);
        return switch (result) {
            case "0" -> false;
            case "1" -> true;
            default -> throw new RealtimeException(result);
        };
    }

    /** Reconciliation samples only classes without reserved writes or delayed release holds. */
    @Override
    public Integer idleAvailability(long roundId, long teachingClassId) {
        String result = run(READ, "availability", Long.toString(roundId), Long.toString(teachingClassId));
        if ("UNAVAILABLE".equals(result) || "NOT_FOUND".equals(result)) return null;
        return Integer.valueOf(result);
    }

    @Override
    public boolean repairIdleAvailability(long roundId, long classId, int observed, int expected) {
        return "1".equals(run(REPAIR, Long.toString(roundId), Long.toString(classId),
                Integer.toString(observed), Integer.toString(expected)));
    }

    @Override
    public boolean confirmBatch(List<Reservation> events) {
        try {
            var replies = redis.executePipelined((RedisCallback<Object>) connection -> {
                for (Reservation event : events) {
                    byte[][] args = Arrays.stream(transitionArgs("confirmed", event))
                            .map(value -> value.getBytes(StandardCharsets.UTF_8)).toArray(byte[][]::new);
                    connection.scriptingCommands().evalSha(TRANSITION.getSha1(), ReturnType.VALUE, 0, args);
                }
                return null;
            });
            return replies.size() == events.size() && replies.stream().allMatch("OK"::equals);
        } catch (DataAccessException unavailable) {
            // Includes NOSCRIPT after restart. The single-event executor reloads the script on retry.
            return false;
        }
    }

    private String[] transitionArgs(String action, Reservation event) {
        return new String[] { action, event.requestId(), event.student(), event.operation(),
                Long.toString(event.roundId()), event.target(), Long.toString(event.teachingClassId()),
                event.enrollmentId(), event.releaseAt() == null ? "" : event.releaseAt().toString() };
    }

    private void transition(String action, Reservation event) {
        String result = run(TRANSITION, transitionArgs(action,event));
        if (!"OK".equals(result)) throw new RealtimeException(result);
    }

    private Reservation reservation(String result) {
        if (!result.startsWith("{")) throw new RealtimeException(result);
        try {
            return json.readValue(result, Reservation.class);
        } catch (JsonProcessingException ex) {
            throw new RealtimeException("UNAVAILABLE");
        }
    }

    private String run(DefaultRedisScript<String> script, String... args) {
        try {
            String result = redis.execute(script, List.of(), (Object[]) args);
            if (result == null) throw new RealtimeException("UNAVAILABLE");
            return result;
        } catch (DataAccessException ex) {
            throw new RealtimeException("UNAVAILABLE");
        }
    }

    private static DefaultRedisScript<String> script(String name) {
        try {
            String prelude = source("ledger-common");
            return new DefaultRedisScript<>(prelude + "\n" + source(name), String.class);
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    private static String source(String name) throws IOException {
        return new ClassPathResource("realtime/" + name + ".lua").getContentAsString(StandardCharsets.UTF_8);
    }
}
