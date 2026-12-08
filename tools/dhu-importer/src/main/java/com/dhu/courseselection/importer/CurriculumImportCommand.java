package com.dhu.courseselection.importer;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

public final class CurriculumImportCommand {
    private static final Set<String> OPTIONS = Set.of(
            "--source-id", "--source-url", "--file", "--fetched-at", "--grade-year",
            "--major", "--plan-version", "--data-dir"
    );

    private CurriculumImportCommand() {
    }

    public static void main(String[] args) throws IOException {
        if (args.length > 0 && args[0].equals("catalog-batch")) {
            CatalogBatchCommand.run(Arrays.copyOfRange(args, 1, args.length));
            return;
        }
        if (args.length > 0 && args[0].equals("import-audit")) {
            ImportAuditCommand.run(Arrays.copyOfRange(args, 1, args.length));
            return;
        }
        if (args.length > 0 && args[0].equals("teaching-draft")) {
            TeachingDraftCommand.run(Arrays.copyOfRange(args, 1, args.length));
            return;
        }
        if (args.length > 0 && args[0].equals("curriculum-draft")) {
            CurriculumDraftCommand.run(Arrays.copyOfRange(args, 1, args.length));
            return;
        }
        if (args.length > 0 && args[0].equals("csv")) {
            ManualCsvImportCommand.run(Arrays.copyOfRange(args, 1, args.length));
            return;
        }
        if (args.length > 0 && args[0].equals("offerings")) {
            OfferingImportCommand.run(Arrays.copyOfRange(args, 1, args.length));
            return;
        }
        var options = parse(args, OPTIONS);
        var source = new PublicCurriculumSource(
                require(options, "--source-id"), URI.create(require(options, "--source-url"))
        );
        var defaults = new CurriculumRows.Context(
                options.get("--grade-year"), options.get("--major"), options.get("--plan-version")
        );
        var dataDirectory = Path.of(options.getOrDefault("--data-dir", "data")).toAbsolutePath();
        var file = options.get("--file");

        PublicCurriculumSource.Document document;
        if (file == null) {
            if (options.containsKey("--fetched-at")) {
                throw new IllegalArgumentException("--fetched-at only applies to a local input");
            }
            document = source.fetch();
        } else {
            document = source.read(Path.of(file), parseFetchedAt(require(options, "--fetched-at")));
        }

        var result = new CurriculumImport(dataDirectory).stage(document, defaults);
        System.out.printf("%s | rows=%d | review=%d | reused=%s%n",
                result.report(), result.acceptedRows(), result.reviewItems(), result.reused());
    }

    static Instant parseFetchedAt(String value) {
        try {
            return Instant.parse(value);
        } catch (DateTimeParseException exception) {
            throw new IllegalArgumentException("--fetched-at must be an ISO 8601 instant", exception);
        }
    }

    static Map<String, String> parse(String[] args, Set<String> allowedOptions) {
        Map<String, String> options = new HashMap<>();
        for (int index = 0; index < args.length; index += 2) {
            String key = args[index];
            if (!allowedOptions.contains(key) || index + 1 >= args.length || args[index + 1].startsWith("--")
                    || args[index + 1].isBlank()) {
                throw new IllegalArgumentException("Expected an option and its value: " + key);
            }
            if (options.putIfAbsent(key, args[index + 1]) != null) {
                throw new IllegalArgumentException("Duplicate option: " + key);
            }
        }
        return options;
    }

    static String require(Map<String, String> options, String key) {
        String value = options.get(key);
        if (value == null) {
            throw new IllegalArgumentException("Missing required option: " + key);
        }
        return value;
    }
}
