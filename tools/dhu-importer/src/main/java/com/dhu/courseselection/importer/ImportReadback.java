package com.dhu.courseselection.importer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;

import static com.dhu.courseselection.importer.ImportAuditCommand.classRow;
import static com.dhu.courseselection.importer.ImportAuditCommand.courseRow;

final class ImportReadback {
    private static final String ACADEMIC = "/api/v1/admin/academic";
    private static final String CODE = "[A-Za-z0-9][A-Za-z0-9._-]*";
    private static final int PAGE_SIZE = 100;
    private static final ObjectMapper JSON = new ObjectMapper();

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final String baseUrl;
    private final String token;

    ImportReadback(String baseUrl, String token) {
        URI uri = URI.create(baseUrl);
        if (uri.getHost() == null || uri.getRawUserInfo() != null || uri.getRawQuery() != null
                || uri.getRawFragment() != null || !allowedScheme(uri)) {
            throw new IllegalArgumentException("Use a project HTTPS base URL or a loopback HTTP address");
        }
        if (token == null || !token.matches("[-A-Za-z0-9._~+/]+=*")) {
            throw new IllegalArgumentException("Set DHU_IMPORT_API_TOKEN to a project access token");
        }
        this.baseUrl = baseUrl.replaceFirst("/+$", "");
        this.token = token;
    }

    private static boolean allowedScheme(URI uri) {
        return "https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme())
                && Set.of("localhost", "127.0.0.1", "[::1]").contains(uri.getHost().toLowerCase(Locale.ROOT));
    }

    Records read(ImportAuditCommand.Scope scope, Target target) throws IOException {
        return switch (scope.dataset()) {
            case "curriculum" -> curriculum(scope, target);
            case "catalog" -> catalog(scope, target);
            case "classes" -> classes(scope, target);
            default -> throw new IllegalArgumentException("Unsupported readback dataset");
        };
    }

    private Records curriculum(ImportAuditCommand.Scope scope, Target target) throws IOException {
        if (target.planId() == null || target.planId() < 1 || !validCode(target.majorCode(), 40)
                || target.batchIds() != null || target.courseCode() != null || target.departmentNames() != null) {
            throw new IllegalArgumentException("Curriculum readback requires planId and majorCode");
        }
        var plan = get(ACADEMIC + "/curriculum/plans/" + target.planId());
        requireScope(number(plan, "id") == target.planId()
                && number(plan, "gradeYear") == scope.gradeYear()
                && field(plan, "majorCode").equalsIgnoreCase(target.majorCode())
                && field(plan, "planVersion").equalsIgnoreCase(scope.planVersion()));
        var rows = new ArrayList<ImportAuditCommand.Row>();
        for (var course : array(plan, "courses")) rows.add(courseRow(field(course, "courseCode")));
        return new Records(List.of(target.planId()), rows);
    }

    private Records catalog(ImportAuditCommand.Scope scope, Target target) throws IOException {
        var batchIds = target.batchIds();
        if (batchIds == null || batchIds.isEmpty() || batchIds.stream().anyMatch(id -> id == null || id < 1)
                || new HashSet<>(batchIds).size() != batchIds.size() || target.planId() != null
                || target.majorCode() != null || target.courseCode() != null || target.departmentNames() != null) {
            throw new IllegalArgumentException("Catalog readback requires distinct positive batchIds");
        }
        var rows = new ArrayList<ImportAuditCommand.Row>();
        var sortedIds = batchIds.stream().sorted().toList();
        for (long id : sortedIds) {
            for (var course : pages(ACADEMIC + "/catalog/batches/" + id + "?", batch -> {
                requireScope(number(batch, "batchId") == id && field(batch, "termCode").equals(scope.term()));
                return batch.path("courses");
            })) {
                rows.add(courseRow(field(course, "courseCode")));
            }
        }
        return new Records(sortedIds, rows);
    }

    private Records classes(ImportAuditCommand.Scope scope, Target target) throws IOException {
        if (target.planId() != null || target.majorCode() != null || target.batchIds() != null
                || target.courseCode() != null && !validCode(target.courseCode(), 64)) {
            throw new IllegalArgumentException("Classes readback accepts courseCode and departmentNames");
        }
        Map<String, String> departmentNames = target.departmentNames() == null ? Map.of() : target.departmentNames();
        if (departmentNames.entrySet().stream().anyMatch(entry -> !validCode(entry.getKey(), 40)
                || entry.getValue() == null || entry.getValue().isBlank())) {
            throw new IllegalArgumentException("departmentNames must map department codes to source names");
        }
        String path = ACADEMIC + "/teaching/tasks";
        String list = path + "?termCode=" + scope.term()
                + (target.courseCode() == null ? "" : "&courseCode=" + target.courseCode()) + "&";
        var ids = new HashSet<Long>();
        var rows = new ArrayList<ImportAuditCommand.Row>();
        for (var task : pages(list, UnaryOperator.identity())) {
            long id = number(task, "id");
            if (id < 1 || !ids.add(id)) throw new IllegalArgumentException("Invalid or repeated teaching task ID");
            var detail = get(path + "/" + id);
            var summary = detail.path("task");
            String course = field(summary, "courseCode");
            String department = field(summary, "departmentCode");
            requireScope(number(summary, "id") == id && field(summary, "termCode").equals(scope.term())
                    && course.equals(field(task, "courseCode")) && department.equals(field(task, "departmentCode"))
                    && (target.courseCode() == null || course.equalsIgnoreCase(target.courseCode())));
            for (var teachingClass : array(detail, "classes")) {
                var section = teachingClass.path("section");
                rows.add(classRow(course, nullableText(section, "selectionNo"), nullableText(section, "classNo"),
                        departmentNames.getOrDefault(department, department)));
            }
        }
        return new Records(ids.stream().sorted().toList(), rows);
    }

    private List<JsonNode> pages(String query, UnaryOperator<JsonNode> unwrap) throws IOException {
        var items = new ArrayList<JsonNode>();
        long total = -1;
        for (int page = 1; ; page++) {
            var data = unwrap.apply(get(query + "page=" + page + "&size=" + PAGE_SIZE));
            var batch = array(data, "items");
            long reported = number(data, "total");
            if (page == 1) total = reported;
            if (reported < 0 || reported != total || number(data, "page") != page
                    || number(data, "size") != PAGE_SIZE || batch.size() != Math.min(PAGE_SIZE, total - items.size())) {
                throw new IOException("Readback pagination changed or returned an incomplete page");
            }
            batch.forEach(items::add);
            if (items.size() == total) return items;
        }
    }

    private JsonNode get(String path) throws IOException {
        var request = HttpRequest.newBuilder(URI.create(baseUrl + path)).timeout(Duration.ofSeconds(30))
                .header("Authorization", "Bearer " + token).header("Accept", "application/json").GET().build();
        HttpResponse<byte[]> response;
        try {
            response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("Project API readback was interrupted", interrupted);
        }
        if (response.statusCode() != 200) {
            throw new IOException("Project API readback returned HTTP " + response.statusCode() + " for " + path);
        }
        // Keep unpublished API response contents out of diagnostics.
        JsonNode responseBody;
        try {
            responseBody = JSON.readTree(response.body());
        } catch (IOException ignored) {
            throw new IOException("Project API response was not valid JSON for " + path);
        }
        if (responseBody == null || !"OK".equals(responseBody.path("code").asText())
                || !responseBody.path("data").isObject()) {
            throw new IOException("Project API readback returned an invalid result for " + path);
        }
        return responseBody.path("data");
    }

    private static void requireScope(boolean matches) {
        if (!matches) throw new IllegalArgumentException("Project API readback does not match the target scope");
    }

    private static boolean validCode(String value, int maxLength) {
        return value != null && value.length() <= maxLength && value.matches(CODE);
    }

    private static JsonNode array(JsonNode data, String name) {
        JsonNode node = data.path(name);
        if (!node.isArray()) throw new IllegalArgumentException("Expected a project API array: " + name);
        return node;
    }

    private static long number(JsonNode data, String name) {
        JsonNode node = data.path(name);
        if (!node.isIntegralNumber() || !node.canConvertToLong()) {
            throw new IllegalArgumentException("Expected a project API integer: " + name);
        }
        return node.longValue();
    }

    private static String field(JsonNode data, String name) {
        String value = nullableText(data, name);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("Expected a project API value: " + name);
        }
        return value;
    }

    private static String nullableText(JsonNode data, String name) {
        JsonNode node = data.path(name);
        if (node.isNull()) return null;
        if (!node.isTextual()) throw new IllegalArgumentException("Expected project API text: " + name);
        return node.textValue();
    }

    record Target(Long planId, String majorCode, List<Long> batchIds, String courseCode,
                  Map<String, String> departmentNames) {
    }

    record Records(List<Long> ids, List<ImportAuditCommand.Row> rows) {
    }
}
