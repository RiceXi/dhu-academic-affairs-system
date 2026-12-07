package com.dhu.courseselection.importer;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

final class ManualCsvReader {
    private final String text;
    private int position;
    private int line = 1;

    private ManualCsvReader(String text) {
        this.text = text.startsWith("\ufeff") ? text.substring(1) : text;
    }

    static Result read(byte[] bytes) {
        try {
            String input = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            return new ManualCsvReader(input.replace("\r\n", "\n").replace('\r', '\n')).readRows();
        } catch (CharacterCodingException exception) {
            return new Result(List.of(), new Problem(null, "INVALID_UTF8"));
        }
    }

    private Result readRows() {
        List<Row> rows = new ArrayList<>();
        while (position < text.length()) {
            int startLine = line;
            List<String> cells = new ArrayList<>();
            do {
                String cell = readCell();
                if (cell == null) return new Result(rows, new Problem(startLine, "MALFORMED_CSV"));
                cells.add(cell);
            } while (consume(','));
            consume('\n');
            if (cells.size() != 1 || !cells.getFirst().isBlank()) {
                rows.add(new Row(startLine, cells));
            }
        }
        return new Result(rows, null);
    }

    private String readCell() {
        if (consume('"')) return readQuotedCell();
        int start = position;
        while (position < text.length()) {
            char current = text.charAt(position);
            if (current == ',' || current == '\n') break;
            if (current == '"') return null;
            position++;
        }
        return text.substring(start, position);
    }

    private String readQuotedCell() {
        StringBuilder value = new StringBuilder();
        while (position < text.length()) {
            char current = text.charAt(position++);
            if (current == '"') {
                if (consume('"')) {
                    value.append('"');
                } else {
                    boolean endOfField = position == text.length() || text.charAt(position) == ','
                            || text.charAt(position) == '\n';
                    return endOfField ? value.toString() : null;
                }
            } else {
                if (current == '\n') line++;
                value.append(current);
            }
        }
        return null;
    }

    private boolean consume(char expected) {
        if (position < text.length() && text.charAt(position) == expected) {
            position++;
            if (expected == '\n') line++;
            return true;
        }
        return false;
    }

    record Row(int line, List<String> cells) {
    }

    record Problem(Integer line, String reason) {
    }

    record Result(List<Row> rows, Problem problem) {
    }
}
