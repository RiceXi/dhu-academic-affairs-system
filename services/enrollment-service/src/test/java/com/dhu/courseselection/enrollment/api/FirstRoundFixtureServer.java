package com.dhu.courseselection.enrollment.api;

import com.dhu.courseselection.enrollment.EnrollmentServiceApplication;
import com.dhu.courseselection.enrollment.selection.AcademicEligibility;
import com.dhu.courseselection.enrollment.selection.FirstRound;
import com.dhu.courseselection.enrollment.selection.FirstRoundLookup;
import com.dhu.courseselection.enrollment.selection.IntentKey;
import com.dhu.courseselection.enrollment.selection.IntentStore;
import com.dhu.courseselection.enrollment.selection.StudentIdentityLookup;
import com.dhu.courseselection.enrollment.selection.SubmittedIntent;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;

import java.time.Instant;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.ConcurrentHashMap;

/** Runs on the test classpath only. Uses the regular HTTP controller and campus JWT validation. */
public class FirstRoundFixtureServer {
    public static void main(String[] args) {
        application().run(args);
    }

    static SpringApplicationBuilder application() {
        return new SpringApplicationBuilder(EnrollmentServiceApplication.class, Adapters.class)
                .properties("enrollment.first-round.enabled=true", "server.address=127.0.0.1");
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Adapters {
        @Bean
        StudentIdentityLookup students(@Value("${demo.student:${BOOTSTRAP_STUDENT_USERNAME:student}}") String username) {
            return subject -> username.equals(subject) ? OptionalLong.of(17) : OptionalLong.empty();
        }

        @Bean
        FirstRoundLookup rounds() {
            var open = new FirstRound(101, 2, 3, Instant.EPOCH, Instant.MAX);
            var closed = new FirstRound(100, 2, 3, Instant.EPOCH, Instant.EPOCH.plusSeconds(1));
            var rounds = java.util.Map.of(open.id(), open, closed.id(), closed);
            return id -> Optional.ofNullable(rounds.get(id));
        }

        @Bean
        AcademicEligibility eligibility() {
            var decisions = java.util.Map.of(205L, AcademicEligibility.Result.ELIGIBLE,
                    206L, AcademicEligibility.Result.INELIGIBLE, 207L, AcademicEligibility.Result.UNAVAILABLE);
            return (key, round) -> key.studentId() == 17
                    ? decisions.getOrDefault(key.teachingClassId(), AcademicEligibility.Result.CLASS_NOT_FOUND)
                    : AcademicEligibility.Result.INELIGIBLE;
        }

        @Bean
        IntentStore store() {
            return new IntentStore() {
                private final ConcurrentHashMap<IntentKey, SubmittedIntent> rows = new ConcurrentHashMap<>();

                @Override
                public Optional<SubmittedIntent> find(IntentKey key) {
                    return Optional.ofNullable(rows.get(key));
                }

                @Override
                public SubmittedIntent insertIfAbsent(SubmittedIntent intent) {
                    return rows.computeIfAbsent(intent.key(), ignored -> intent);
                }
            };
        }
    }
}
