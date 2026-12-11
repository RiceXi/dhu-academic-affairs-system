package com.dhu.courseselection.enrollment.selection.academic;

import com.dhu.courseselection.common.api.BusinessException;
import com.dhu.courseselection.common.api.ErrorCode;
import com.dhu.courseselection.enrollment.selection.StudentIdentityLookup;
import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Optional;
import java.util.OptionalLong;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.util.UriComponentsBuilder;

final class CampusAcademicClient implements StudentIdentityLookup {
    private static final String PATH = "/api/v1/internal/academic/enrollment";
    private final RestClient client;
    private final URI origin;

    CampusAcademicClient(String baseUrl, String token) {
        this(origin(baseUrl), client(token));
    }

    CampusAcademicClient(URI origin, RestClient client) {
        this.origin = origin;
        this.client = client;
    }

    private static RestClient client(String token) {
        if (token == null || token.length() < 32 || !token.matches("[A-Za-z0-9._~+/=-]+")) {
            throw new IllegalArgumentException("Invalid first-round service credential configuration");
        }
        var http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2))
                .followRedirects(HttpClient.Redirect.NEVER).build();
        var factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(Duration.ofSeconds(3));
        return RestClient.builder().requestFactory(factory).defaultHeaders(h -> h.setBearerAuth(token)).build();
    }

    private static URI origin(String value) {
        var url = URI.create(value);
        boolean loopback = "localhost".equals(url.getHost()) || "127.0.0.1".equals(url.getHost()) || "[::1]".equals(url.getHost());
        if (!("https".equalsIgnoreCase(url.getScheme()) || ("http".equalsIgnoreCase(url.getScheme()) && loopback))
                || url.getHost() == null || url.getUserInfo() != null || url.getQuery() != null || url.getFragment() != null
                || (!url.getPath().isEmpty() && !url.getPath().equals("/"))) {
            throw new IllegalArgumentException("Academic URL must be an HTTPS origin or local HTTP origin");
        }
        return url;
    }

    @Override
    public OptionalLong findStudentId(String subject) {
        if (subject == null || subject.isBlank() || subject.length() > 64) return OptionalLong.empty();
        var uri = UriComponentsBuilder.fromUri(origin.resolve(PATH + "/student-binding"))
                .queryParam("username", "{subject}").encode().buildAndExpand(subject).toUri();
        var result = data(uri);
        if (result.isEmpty()) return OptionalLong.empty();
        var id = result.get().path("studentId");
        if (!id.isIntegralNumber() || !id.canConvertToLong() || id.longValue() <= 0) throw unavailable();
        return OptionalLong.of(id.longValue());
    }

    JsonNode classFacts(long termId, long classId, Long studentId) {
        var uri = UriComponentsBuilder.fromUri(origin.resolve(PATH + "/terms/" + termId + "/teaching-classes/" + classId));
        if (studentId != null) uri.queryParam("studentId", studentId);
        return data(uri.build().toUri()).orElseThrow(CampusAcademicClient::unavailable);
    }

    private Optional<JsonNode> data(URI uri) {
        try {
            var response = client.get().uri(uri).accept(MediaType.APPLICATION_JSON).retrieve().toEntity(JsonNode.class);
            var body = response.getBody();
            if (!response.getStatusCode().is2xxSuccessful() || body == null || !"OK".equals(body.path("code").textValue())
                    || !body.path("data").isObject()) throw unavailable();
            return Optional.of(body.get("data"));
        } catch (RestClientResponseException e) {
            if (e.getStatusCode().value() == 404) {
                try {
                    var error = e.getResponseBodyAs(JsonNode.class);
                    if (error != null && ErrorCode.NOT_FOUND.code().equals(error.path("code").textValue())) return Optional.empty();
                } catch (RestClientException ignored) {
                    // Gateways and mixed deployments can return non-contract 404 bodies.
                }
            }
            throw unavailable();
        } catch (RestClientException e) {
            throw unavailable();
        }
    }

    private static BusinessException unavailable() {
        return new BusinessException(ErrorCode.ENROLLMENT_ACADEMIC_DATA_UNAVAILABLE);
    }
}
