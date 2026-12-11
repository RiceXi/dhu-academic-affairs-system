package com.dhu.courseselection.enrollment.selection.allocation;

import com.dhu.courseselection.enrollment.selection.IntentKey;
import com.dhu.courseselection.enrollment.selection.academic.FirstRoundAcademicSnapshot;
import com.dhu.courseselection.enrollment.selection.academic.FirstRoundAcademicSnapshot.Slot;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class FirstRoundDraw {
    static final String VERSION = "class-sha256-tier-v1";

    record Decision(IntentKey key, Integer tier, String lotteryKey, String outcome, String reason) {}
    record Drawn(List<Decision> decisions, List<FirstRoundAllocation.ClassBalance> balances) {}
    private record Ticket(IntentKey key, int tier, String lotteryKey) {}
    private static final Comparator<Ticket> TICKET_ORDER = Comparator.comparingInt(Ticket::tier)
            .thenComparing(Ticket::lotteryKey).thenComparingLong(t -> t.key().studentId());

    static Drawn run(long roundId, byte[] seed, FirstRoundAcademicSnapshot facts, List<IntentKey> candidates) {
        List<Decision> decisions = new ArrayList<>();
        Map<Long, List<Ticket>> applicants = new HashMap<>();
        for (var key : candidates) {
            long student = key.studentId();
            long section = key.teachingClassId();
            String rank = hash(seed, (byte) 2, roundId, section, student);
            switch (facts.assess(student, section)) {
                case UNAVAILABLE, CLASS_NOT_FOUND -> throw new FirstRoundAllocation.Rejected(
                        FirstRoundAllocation.Failure.INPUT_UNAVAILABLE);
                case INELIGIBLE -> decisions.add(new Decision(key, null, rank, "REJECTED", "ACADEMIC_INELIGIBLE"));
                case ELIGIBLE -> applicants.computeIfAbsent(section, ignored -> new ArrayList<>())
                        .add(new Ticket(key, facts.rule(student, section).priorityTier(), rank));
            }
        }

        // Keep the output order reproducible for academic rejections as well as lottery entries.
        decisions.sort(Comparator.comparingLong((Decision d) -> d.key().teachingClassId())
                .thenComparingLong(d -> d.key().studentId()));
        Map<Long, AddedCourses> students = new HashMap<>();
        var balances = new ArrayList<FirstRoundAllocation.ClassBalance>();
        var classRanks = new HashMap<Long, String>();
        facts.classes().keySet().forEach(id -> classRanks.put(id, hash(seed, (byte) 1, roundId, id)));
        var sections = classRanks.keySet().stream()
                .sorted(Comparator.<Long, String>comparing(classRanks::get).thenComparingLong(Long::longValue)).toList();
        for (long section : sections) {
            var teaching = facts.classes().get(section);
            int available = teaching.capacity() - teaching.occupiedSeats();
            int admitted = 0;
            for (var ticket : applicants.getOrDefault(section, List.of()).stream().sorted(TICKET_ORDER).toList()) {
                long student = ticket.key().studentId();
                var added = students.computeIfAbsent(student, ignored -> new AddedCourses());
                BigDecimal cost = facts.rule(student, section).courseCredits();
                String conflict = added.conflict(facts, student, section, cost);
                if (conflict != null) {
                    decisions.add(new Decision(ticket.key(), ticket.tier(), ticket.lotteryKey(), "REJECTED", conflict));
                } else if (admitted == available) {
                    decisions.add(new Decision(ticket.key(), ticket.tier(), ticket.lotteryKey(), "WAITLISTED", "CAPACITY"));
                } else {
                    added.credits = added.credits.add(cost);
                    added.courseCodes.add(teaching.courseCode());
                    added.slots.addAll(teaching.slots());
                    admitted++;
                    decisions.add(new Decision(ticket.key(), ticket.tier(), ticket.lotteryKey(), "ADMITTED", "ALLOCATED"));
                }
            }
            balances.add(new FirstRoundAllocation.ClassBalance(section, teaching.capacity(), teaching.occupiedSeats(),
                    admitted, available - admitted));
        }
        return new Drawn(List.copyOf(decisions), List.copyOf(balances));
    }

    private static final class AddedCourses {
        BigDecimal credits = BigDecimal.ZERO;
        final Set<String> courseCodes = new HashSet<>();
        final List<Slot> slots = new ArrayList<>();

        String conflict(FirstRoundAcademicSnapshot facts, long student, long section, BigDecimal cost) {
            var teaching = facts.classes().get(section);
            if (courseCodes.contains(teaching.courseCode())) {
                return "DUPLICATE_COURSE";
            }
            var learner = facts.students().get(student);
            if (learner.currentCredits().add(credits).add(cost).compareTo(learner.creditLimit()) > 0) {
                return "CREDIT_LIMIT";
            }
            for (var existing : slots) {
                for (var next : teaching.slots()) {
                    if (existing.overlaps(next)) {
                        return "TIME_CONFLICT";
                    }
                }
            }
            return null;
        }
    }

    static String candidateDigest(long roundId, List<IntentKey> candidates) {
        var digest = sha256();
        digest.update("T13-CANDIDATES-v1".getBytes(StandardCharsets.US_ASCII));
        digest.update((byte) 0);
        var pair = ByteBuffer.allocate(2 * Long.BYTES);
        digest.update(pair.putLong(roundId).putLong(candidates.size()).array());
        candidates.stream().sorted(Comparator.comparingLong(IntentKey::studentId)
                .thenComparingLong(IntentKey::teachingClassId)).forEach(key -> {
            pair.clear();
            digest.update(pair.putLong(key.studentId()).putLong(key.teachingClassId()).array());
        });
        return HexFormat.of().formatHex(digest.digest());
    }

    // Domain byte + 32 seed bytes + signed, big-endian 64-bit IDs. Hex order equals unsigned byte order.
    private static String hash(byte[] seed, byte domain, long... ids) {
        var digest = sha256();
        digest.update(domain);
        digest.update(seed);
        var bytes = ByteBuffer.allocate(Long.BYTES * ids.length);
        for (long id : ids) {
            bytes.putLong(id);
        }
        return HexFormat.of().formatHex(digest.digest(bytes.array()));
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException(unavailable);
        }
    }

    private FirstRoundDraw() {}
}
