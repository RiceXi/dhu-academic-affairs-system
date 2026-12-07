package com.dhu.courseselection.importer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Stream;

import static com.dhu.courseselection.importer.HtmlOfferingParser.Dataset.CATALOG;
import static com.dhu.courseselection.importer.HtmlOfferingParser.Dataset.CLASSES;

final class OfferingSnapshotDiff {
    private static final ObjectMapper JSON = new ObjectMapper();

    private OfferingSnapshotDiff() {
    }

    static Report compare(OfferingImportCommand.Preview previous, OfferingImportCommand.Preview current) {
        requireComparable(previous, current);
        if (Instant.parse(previous.fetchedAt()).isAfter(Instant.parse(current.fetchedAt()))) {
            throw new IllegalArgumentException("Baseline capture time must not be later than the current capture");
        }
        var before = previous.result();
        var after = current.result();
        var catalog = changes(before.catalog(), after.catalog(), HtmlOfferingParser.Course::courseCode,
                deletionGuards(CATALOG, previous, current));

        var classGuards = deletionGuards(CLASSES, previous, current);
        var classKey = classKey(before.classes(), after.classes(), classGuards);
        var classes = changes(before.classes(), after.classes(), classKey, classGuards);
        return new Report(previous.batchId(), current.batchId(), current.term(), current.scope(),
                Instant.parse(previous.fetchedAt()).toString(), Instant.parse(current.fetchedAt()).toString(),
                catalog, classes);
    }

    private static void requireComparable(OfferingImportCommand.Preview previous, OfferingImportCommand.Preview current) {
        if (!previous.sourceId().equals(current.sourceId()) || !previous.sourceUrl().equals(current.sourceUrl())
                || !previous.term().equals(current.term()) || !previous.scope().equals(current.scope())) {
            throw new IllegalArgumentException("Offering previews must have the same source, term and scope");
        }
    }

    private static List<String> deletionGuards(HtmlOfferingParser.Dataset dataset, OfferingImportCommand.Preview previous,
                                               OfferingImportCommand.Preview current) {
        List<String> guards = new ArrayList<>();
        if (current.scope().isEmpty()) guards.add("SCOPE_UNDECLARED");
        addCoverageGuards(guards, dataset, previous, "PREVIOUS");
        addCoverageGuards(guards, dataset, current, "CURRENT");
        return guards;
    }

    private static void addCoverageGuards(List<String> guards, HtmlOfferingParser.Dataset dataset,
                                          OfferingImportCommand.Preview preview, String prefix) {
        if (!preview.completeFor().contains(dataset)) guards.add(prefix + "_NOT_DECLARED_COMPLETE");
        if (!preview.result().observedTables().contains(dataset)) guards.add(prefix + "_TABLE_NOT_RECOGNIZED");
        if (!preview.result().reviewItems().isEmpty()) guards.add(prefix + "_HAS_REVIEW_ITEMS");
    }

    private static Function<HtmlOfferingParser.TeachingClass, String> classKey(
            List<HtmlOfferingParser.TeachingClass> previous, List<HtmlOfferingParser.TeachingClass> current,
            List<String> guards
    ) {
        var records = Stream.concat(previous.stream(), current.stream()).toList();
        if (records.stream().allMatch(section -> !section.selectionNo().isEmpty())) {
            return section -> "selection/" + section.selectionNo();
        }
        if (records.stream().allMatch(section -> !section.classNo().isEmpty())) {
            return HtmlOfferingParser.TeachingClass::classNumberKey;
        }
        guards.add("NO_COMMON_CLASS_IDENTIFIER");
        return HtmlOfferingParser.TeachingClass::preferredKey;
    }

    private static <T> Changes<T> changes(List<T> previous, List<T> current, Function<T, String> key,
                                          List<String> guards) {
        Map<String, T> unmatched = index(previous, key);
        Map<String, T> now = index(current, key);
        List<T> added = new ArrayList<>();
        List<Modification<T>> modified = new ArrayList<>();
        int unchanged = 0;
        for (var entry : now.entrySet()) {
            T before = unmatched.remove(entry.getKey());
            T after = entry.getValue();
            if (before == null) {
                added.add(after);
            } else if (businessFields(before).equals(businessFields(after))) {
                unchanged++;
            } else {
                modified.add(new Modification<>(entry.getKey(), before, after));
            }
        }
        List<T> removed = guards.isEmpty() ? List.copyOf(unmatched.values()) : List.of();
        int unconfirmedMissing = guards.isEmpty() ? 0 : unmatched.size();
        return new Changes<>(List.copyOf(added), List.copyOf(modified), removed, unchanged, unconfirmedMissing,
                List.copyOf(guards));
    }

    private static <T> Map<String, T> index(List<T> records, Function<T, String> key) {
        Map<String, T> result = new TreeMap<>();
        for (T record : records) {
            if (result.putIfAbsent(key.apply(record), record) != null) {
                throw new IllegalArgumentException("A snapshot contains duplicate identities for comparison");
            }
        }
        return result;
    }

    private static ObjectNode businessFields(Object record) {
        ObjectNode fields = JSON.valueToTree(record);
        fields.remove("sourceLocation");
        return fields;
    }

    record Modification<T>(String identity, T before, T after) {
    }

    record Changes<T>(List<T> added, List<Modification<T>> modified, List<T> removed, int unchanged,
                      int unconfirmedMissing, List<String> deletionGuards) {
    }

    record Report(String previousBatchId, String currentBatchId, String term, String scope,
                  String previousFetchedAt, String currentFetchedAt, Changes<HtmlOfferingParser.Course> catalog,
                  Changes<HtmlOfferingParser.TeachingClass> classes) {
    }
}
