package com.dhu.courseselection.importer;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;

import static com.dhu.courseselection.importer.CurriculumRows.*;

final class CurriculumImport {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String PARSER_VERSION = "t07-3";
    private final Path data;

    CurriculumImport(Path data) {
        this.data = data;
    }

    Result stage(PublicCurriculumSource.Document document, Context defaults) throws IOException {
        var source = document.source();
        String contentHash = sha256(document.bytes());
        String batchId = sha256(JSON.writeValueAsBytes(List.of(
                source.id(), source.uri().toASCIIString(), contentHash, document.format().extension,
                PARSER_VERSION, defaults
        )));
        String rawFileId = "dhu/" + source.id() + "/" + contentHash + "." + document.format().extension;
        Path raw = data.resolve("raw").resolve(rawFileId);
        Path staged = data.resolve("normalized/dhu").resolve(batchId).resolve("curriculum-courses.jsonl");
        Path rejected = data.resolve("reports/dhu").resolve(batchId).resolve("rejected-records.json");
        Path summary = rejected.resolveSibling("import-summary.json");
        Files.createDirectories(summary.getParent());

        try (var channel = FileChannel.open(summary.resolveSibling(".lock"), StandardOpenOption.CREATE,
                    StandardOpenOption.WRITE);
                var lock = channel.lock()) {
            if (!Files.isRegularFile(raw)) {
                writeAtomically(raw, file -> Files.write(file, document.bytes()));
            }
            Summary previous = Files.isRegularFile(summary) ? JSON.readValue(summary.toFile(), Summary.class) : null;
            if (previous != null && Files.isRegularFile(staged) && Files.isRegularFile(rejected)) {
                return new Result(summary, previous.acceptedRows(), previous.reviewItems(), true);
            }
            var provenance = new Provenance(source.id(), source.uri().toASCIIString(),
                    previous == null ? document.fetchedAt().toString() : previous.source().fetchedAt(),
                    contentHash, PARSER_VERSION, rawFileId);
            var parsed = parse(document);
            var validated = validate(parsed, defaults);
            var report = new Summary(batchId, provenance, defaults, parsed.attachmentUrls(), validated.courses().size(),
                    validated.reviewItems().size(), validated.reviewItems().isEmpty() ? "STAGED" : "REVIEW_REQUIRED");

            writeAtomically(staged, file -> {
                try (BufferedWriter writer = Files.newBufferedWriter(file)) {
                    for (var course : validated.courses()) {
                        ObjectNode record = JSON.valueToTree(course);
                        record.set("source", JSON.valueToTree(provenance));
                        writer.write(JSON.writeValueAsString(record));
                        writer.newLine();
                    }
                }
            });
            writeAtomically(rejected, file -> JSON.writerWithDefaultPrettyPrinter()
                    .writeValue(file.toFile(), validated.reviewItems()));
            // Publish the summary last so a partial batch will be rebuilt on retry.
            writeAtomically(summary, file -> JSON.writerWithDefaultPrettyPrinter().writeValue(file.toFile(), report));
            return new Result(summary, report.acceptedRows(), report.reviewItems(), false);
        }
    }

    private Parsed parse(PublicCurriculumSource.Document source) {
        try {
            return switch (source.format()) {
                case HTML -> new HtmlCurriculumParser().parse(source);
                case PDF -> new PdfCurriculumParser().parse(source);
            };
        } catch (IOException exception) {
            return new Parsed(List.of(), List.of(
                    new ReviewItem(new Location(null, null, null), "DOCUMENT_TEXT_UNREADABLE", List.of())
            ));
        }
    }

    static void writeAtomically(Path target, FileWriter writer) throws IOException {
        Files.createDirectories(target.getParent());
        Path temporary = Files.createTempFile(target.getParent(), "curriculum-", ".tmp");
        try {
            writer.write(temporary);
            try {
                Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException exception) {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    @FunctionalInterface
    interface FileWriter {
        void write(Path file) throws IOException;
    }

    record Provenance(
            String sourceId, String sourceUrl, String fetchedAt, String contentHash, String parserVersion,
            String rawFileId
    ) {
    }

    record Summary(
            String batchId, Provenance source, Context defaults, List<String> attachmentUrls, int acceptedRows,
            int reviewItems, String status
    ) {
    }

    record Result(Path report, int acceptedRows, int reviewItems, boolean reused) {
    }
}
