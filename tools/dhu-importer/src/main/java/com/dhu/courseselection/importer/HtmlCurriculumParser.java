package com.dhu.courseselection.importer;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.LinkedHashSet;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static com.dhu.courseselection.importer.CurriculumRows.*;

final class HtmlCurriculumParser {
    private static final int MAX_COLUMNS = 128;
    private static final int MAX_SPAN = 2000;

    Parsed parse(PublicCurriculumSource.Document source) throws IOException {
        var html = Jsoup.parse(new ByteArrayInputStream(source.bytes()), null, source.source().uri().toString());
        List<Candidate> candidates = new ArrayList<>();
        List<ReviewItem> reviews = new ArrayList<>();
        List<String> attachments = readAttachments(html, source.source());
        var tables = html.select("table");
        for (int index = 0; index < tables.size(); index++) {
            int tableNumber = index + 1;
            Element table = tables.get(index);
            try {
                readTable(table, tableNumber, candidates);
            } catch (IllegalArgumentException exception) {
                reviews.add(new ReviewItem(new Location(null, tableNumber, null), "UNSUPPORTED_HTML_TABLE", List.of()));
            }
        }
        if (candidates.isEmpty() && reviews.isEmpty()) {
            String reason = attachments.isEmpty() ? "NO_CURRICULUM_TABLE" : "HTML_REFERENCES_PDF";
            reviews.add(new ReviewItem(new Location(null, null, null), reason, List.of()));
        }
        return new Parsed(candidates, reviews, attachments);
    }

    private List<String> readAttachments(Element html, PublicCurriculumSource source) {
        var urls = new LinkedHashSet<String>();
        for (Element element : html.select("a[href], iframe[src], embed[src], object[data], [pdfsrc]")) {
            for (String attribute : List.of("href", "src", "data", "pdfsrc")) {
                if (!element.hasAttr(attribute)) continue;
                try {
                    var uri = source.uri().resolve(element.attr(attribute).strip());
                    String path = uri.getPath();
                    if (path != null && path.toLowerCase(Locale.ROOT).endsWith(".pdf")) {
                        urls.add(new PublicCurriculumSource(source.id(), uri).uri().toASCIIString());
                    }
                } catch (IllegalArgumentException ignored) {
                    // An attachment is a reference only if its URL is valid for this source.
                }
            }
        }
        return List.copyOf(urls);
    }

    private void readTable(Element table, int tableNumber, List<Candidate> candidates) {
        Map<Integer, Span> pending = new HashMap<>();
        List<Column> columns = List.of();
        List<Candidate> tableRows = new ArrayList<>();
        int rowNumber = 0;
        for (Element row : table.select("tr")) {
            if (row.closest("table") != table) continue;
            rowNumber++;
            List<String> cells = readRow(row, pending);
            var fields = cells.stream().map(Field::fromHeader).toList();
            if (isCourseHeader(fields)) {
                columns = cells.stream().map(Column::fromHeader).toList();
            } else if (!columns.isEmpty() && row.children().stream().anyMatch(cell -> cell.tagName().equals("td"))) {
                if (cells.stream().map(CurriculumRows::clean).anyMatch(text -> !text.isEmpty())) {
                    tableRows.add(new Candidate(new Location(null, tableNumber, rowNumber), values(columns, cells)));
                }
            }
        }
        candidates.addAll(tableRows);
    }

    private Map<Field, String> values(List<Column> columns, List<String> cells) {
        Map<Field, String> fields = new EnumMap<>(Field.class);
        List<String> markedTerms = new ArrayList<>();
        for (int index = 0; index < Math.min(columns.size(), cells.size()); index++) {
            var column = columns.get(index);
            String value = clean(cells.get(index));
            if (column.field() != null) {
                fields.putIfAbsent(column.field(), value);
            } else if (column.term() != null && !value.matches("[-—–]?|0|0\\.0+")) {
                markedTerms.add(column.term());
            }
        }
        if (!markedTerms.isEmpty()) {
            String gridTerm = String.join(",", markedTerms);
            String explicit = fields.getOrDefault(Field.SUGGESTED_TERM, "");
            fields.put(Field.SUGGESTED_TERM, explicit.isEmpty() || explicit.equalsIgnoreCase(gridTerm)
                    ? gridTerm : explicit + "," + gridTerm);
        }
        return fields;
    }

    private List<String> readRow(Element row, Map<Integer, Span> pending) {
        Map<Integer, String> slots = new HashMap<>();
        pending.forEach((column, span) -> slots.put(column, span.value()));
        pending.replaceAll((column, span) -> new Span(span.value(), span.remaining() - 1));
        pending.values().removeIf(span -> span.remaining() == 0);

        int column = 0;
        for (Element cell : row.children()) {
            if (!cell.tagName().equals("td") && !cell.tagName().equals("th")) continue;
            while (slots.containsKey(column)) column++;
            int width = spanSize(cell, "colspan", MAX_COLUMNS);
            int height = spanSize(cell, "rowspan", MAX_SPAN);
            if (column + width > MAX_COLUMNS) {
                throw new IllegalArgumentException("Too many table columns");
            }
            String value = cell.text();
            for (int offset = 0; offset < width; offset++) {
                int position = column + offset;
                if (slots.putIfAbsent(position, value) != null) {
                    throw new IllegalArgumentException("Overlapping table cells");
                }
                if (height > 1) pending.put(position, new Span(value, height - 1));
            }
            column += width;
        }

        int length = slots.keySet().stream().mapToInt(Integer::intValue).max().orElse(-1) + 1;
        List<String> cells = new ArrayList<>(length);
        for (int index = 0; index < length; index++) {
            cells.add(slots.getOrDefault(index, ""));
        }
        return cells;
    }

    private int spanSize(Element cell, String attribute, int maximum) {
        if (!cell.hasAttr(attribute)) return 1;
        int span = Integer.parseInt(cell.attr(attribute));
        if (span < 1 || span > maximum) {
            throw new IllegalArgumentException("Unsupported table span");
        }
        return span;
    }

    private record Span(String value, int remaining) {
    }

    private record Column(Field field, String term) {
        static Column fromHeader(String header) {
            String normalized = clean(header).toUpperCase(Locale.ROOT);
            return new Column(Field.fromHeader(header), termCode(normalized) ? normalized : null);
        }
    }
}
