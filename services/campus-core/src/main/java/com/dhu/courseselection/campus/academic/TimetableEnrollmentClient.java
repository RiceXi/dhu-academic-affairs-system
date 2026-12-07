package com.dhu.courseselection.campus.academic;

import com.dhu.courseselection.common.api.ApiResponse;
import com.dhu.courseselection.common.api.BusinessException;
import com.dhu.courseselection.common.api.ErrorCode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;

@Component
class TimetableEnrollmentClient {
    private static final String CLASSES = "/api/v1/enrollment/me/teaching-classes";
    private static final ParameterizedTypeReference<ApiResponse<ConfirmedClasses>> RESPONSE =
            new ParameterizedTypeReference<>() {};

    private final RestClient client;
    private final URI classesUri;

    TimetableEnrollmentClient(RestClient.Builder builder,
                             @Value("${app.timetable.enrollment-base-url:}") String baseUrl) {
        classesUri = baseUrl.isBlank() ? null : classesUri(baseUrl);
        var http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2))
                .followRedirects(HttpClient.Redirect.NEVER).build();
        var factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(Duration.ofSeconds(2));
        client = builder.requestFactory(factory).build();
    }

    boolean configured() {
        return classesUri != null;
    }

    List<Long> confirmedClasses(String accessToken) {
        if (accessToken == null) throw new BusinessException(ErrorCode.UNAUTHORIZED);
        try {
            var response = client.get().uri(classesUri).headers(headers -> headers.setBearerAuth(accessToken))
                    .retrieve().toEntity(RESPONSE);
            var body = response.getBody();
            var ids = body == null || body.data() == null ? null : body.data().teachingClassIds();
            if (!response.getStatusCode().is2xxSuccessful() || body == null || !"OK".equals(body.code())
                    || ids == null || ids.stream().anyMatch(id -> id == null || id <= 0)) {
                throw unavailable();
            }
            return ids.stream().distinct().toList();
        } catch (RestClientException exception) {
            throw unavailable();
        }
    }

    private static URI classesUri(String baseUrl) {
        URI uri = URI.create(baseUrl.strip());
        String path = uri.getRawPath();
        if (!("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                || uri.getHost() == null || uri.getUserInfo() != null || uri.getRawQuery() != null
                || uri.getRawFragment() != null || !(path.isEmpty() || path.equals("/"))) {
            throw new IllegalArgumentException("TIMETABLE_ENROLLMENT_BASE_URL must be an HTTP(S) origin");
        }
        return uri.resolve(CLASSES);
    }

    private BusinessException unavailable() {
        return new BusinessException(ErrorCode.ENROLLMENT_UNAVAILABLE, "个人选课结果暂不可用");
    }

    record ConfirmedClasses(List<Long> teachingClassIds) {
    }
}
