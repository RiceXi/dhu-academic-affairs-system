package com.dhu.courseselection.importer;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;

import java.io.IOException;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static com.dhu.courseselection.importer.CurriculumRows.*;

final class PdfCurriculumParser {
    private static final int MAX_PAGES = 400;
    private static final float HEADER_CELL_GAP = 7f;

    Parsed parse(PublicCurriculumSource.Document source) throws IOException {
        try (var pdf = Loader.loadPDF(source.bytes())) {
            if (pdf.getNumberOfPages() > MAX_PAGES) {
                return new Parsed(List.of(), List.of(
                        new ReviewItem(new Location(null, null, null), "PDF_PAGE_LIMIT", List.of())
                ));
            }
            var layout = new LayoutStripper();
            layout.getText(pdf);
            List<Candidate> candidates = new ArrayList<>();
            List<ReviewItem> reviews = new ArrayList<>();
            for (int page = 1; page <= pdf.getNumberOfPages(); page++) {
                readPage(page, layout.lines.getOrDefault(page, List.of()), candidates, reviews);
            }
            return new Parsed(candidates, reviews);
        }
    }

    private void readPage(int page, List<List<Glyph>> lines, List<Candidate> candidates, List<ReviewItem> reviews) {
        if (lines.isEmpty()) {
            reviews.add(new ReviewItem(new Location(page, null, null), "PDF_TEXT_LAYER_MISSING", List.of()));
            return;
        }
        List<Column> columns = List.of();
        Candidate pending = null;
        boolean precedingNameFragment = false;
        boolean recognizedHeader = false;
        for (int row = 0; row < lines.size(); row++) {
            var line = lines.get(row);
            var location = new Location(page, null, row + 1);
            List<Column> header = header(line);
            if (!header.isEmpty()) {
                if (pending != null) candidates.add(pending);
                pending = null;
                precedingNameFragment = false;
                columns = header;
                recognizedHeader = true;
                continue;
            }
            if (columns.isEmpty()) continue;

            var values = values(line, columns);
            boolean hasCode = courseCode(values.getOrDefault(Field.COURSE_CODE, "").toUpperCase(Locale.ROOT));
            boolean hasName = !values.getOrDefault(Field.COURSE_NAME, "").isBlank();
            boolean hasCredits = !values.getOrDefault(Field.CREDITS, "").isBlank();
            boolean looksLikeCourse = hasCode && (hasName || hasCredits) || hasName && hasCredits;
            if (looksLikeCourse) {
                if (pending != null) candidates.add(pending);
                pending = precedingNameFragment ? null : new Candidate(location, values);
                if (precedingNameFragment) reviews.add(multiline(location));
                precedingNameFragment = false;
            } else if (hasName && values.size() == 1) {
                if (pending != null) {
                    reviews.add(multiline(pending.location()));
                    pending = null;
                } else {
                    reviews.add(multiline(location));
                }
                precedingNameFragment = true;
            } else {
                if (pending != null) candidates.add(pending);
                pending = null;
                precedingNameFragment = false;
                if (values.keySet().stream().anyMatch(field -> field != Field.CATEGORY)) {
                    columns = List.of();
                }
            }
        }
        if (pending != null) candidates.add(pending);
        if (!recognizedHeader && hasPossibleContinuation(lines)) {
            reviews.add(new ReviewItem(new Location(page, null, null), "PDF_TABLE_HEADER_UNRECOGNIZED", List.of()));
        }
    }

    private boolean hasPossibleContinuation(List<List<Glyph>> lines) {
        return lines.stream().map(this::segments)
                .filter(cells -> cells.size() >= 3)
                .anyMatch(cells -> cells.stream().anyMatch(cell -> cell.text().matches("[0-9]{5,8}"))
                        && cells.stream().anyMatch(cell -> cell.text().matches("[0-9]{1,2}\\.[0-9]{1,3}")));
    }

    private ReviewItem multiline(Location location) {
        return new ReviewItem(location, "PDF_MULTILINE_ROW_REQUIRES_REVIEW", List.of(Field.COURSE_NAME.key));
    }

    private List<Column> header(List<Glyph> line) {
        List<Segment> segments = segments(line);
        var fields = segments.stream().map(segment -> Field.fromHeader(segment.text())).toList();
        if (!isCourseHeader(fields)) return List.of();

        List<Column> columns = new ArrayList<>();
        for (int index = 0; index < segments.size(); index++) {
            float boundary = index == 0 ? Float.NEGATIVE_INFINITY
                    : (segments.get(index - 1).center() + segments.get(index).center()) / 2;
            columns.add(new Column(boundary, fields.get(index)));
        }
        return columns;
    }

    private List<Segment> segments(List<Glyph> line) {
        List<Segment> segments = new ArrayList<>();
        List<Glyph> cell = new ArrayList<>();
        for (Glyph glyph : line) {
            if (!cell.isEmpty() && glyph.left() - cell.getLast().right() > HEADER_CELL_GAP) {
                segments.add(segment(cell));
                cell.clear();
            }
            cell.add(glyph);
        }
        if (!cell.isEmpty()) segments.add(segment(cell));
        return segments;
    }

    private Segment segment(List<Glyph> glyphs) {
        float center = (glyphs.getFirst().left() + glyphs.getLast().right()) / 2;
        return new Segment(center, text(glyphs));
    }

    private Map<Field, String> values(List<Glyph> line, List<Column> columns) {
        Map<Field, List<Glyph>> cells = new EnumMap<>(Field.class);
        int column = 0;
        for (Glyph glyph : line) {
            while (column + 1 < columns.size() && glyph.center() >= columns.get(column + 1).boundary()) column++;
            Field field = columns.get(column).field();
            if (field != null) cells.computeIfAbsent(field, ignored -> new ArrayList<>()).add(glyph);
        }
        Map<Field, String> values = new EnumMap<>(Field.class);
        cells.forEach((field, glyphs) -> {
            String value = text(glyphs);
            if (!value.isBlank()) values.put(field, value);
        });
        return values;
    }

    private String text(List<Glyph> glyphs) {
        var text = new StringBuilder();
        float previousRight = glyphs.getFirst().left();
        for (Glyph glyph : glyphs) {
            if (glyph.left() - previousRight > 2f) text.append(' ');
            text.append(glyph.text());
            previousRight = glyph.right();
        }
        return clean(text.toString());
    }

    private record Glyph(float left, float right, String text) {
        float center() {
            return (left + right) / 2;
        }
    }

    private record Segment(float center, String text) {
    }

    private record Column(float boundary, Field field) {
    }

    private static final class LayoutStripper extends PDFTextStripper {
        private final Map<Integer, List<List<Glyph>>> lines = new HashMap<>();
        private final List<Glyph> currentLine = new ArrayList<>();

        private LayoutStripper() throws IOException {
            setSortByPosition(true);
        }

        @Override
        protected void writeString(String text, List<TextPosition> positions) {
            for (TextPosition position : positions) {
                if (!position.getUnicode().isBlank()) {
                    float left = position.getXDirAdj();
                    currentLine.add(new Glyph(left, left + position.getWidthDirAdj(), position.getUnicode()));
                }
            }
        }

        @Override
        protected void writeLineSeparator() {
            if (!currentLine.isEmpty()) {
                currentLine.sort(java.util.Comparator.comparingDouble(Glyph::left));
                lines.computeIfAbsent(getCurrentPageNo(), ignored -> new ArrayList<>()).add(List.copyOf(currentLine));
                currentLine.clear();
            }
        }

        @Override
        protected void endPage(PDPage page) {
            writeLineSeparator();
        }
    }
}
