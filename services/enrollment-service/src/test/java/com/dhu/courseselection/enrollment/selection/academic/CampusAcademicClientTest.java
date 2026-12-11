package com.dhu.courseselection.enrollment.selection.academic;

import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

import com.dhu.courseselection.common.api.BusinessException;
import com.dhu.courseselection.common.api.ErrorCode;
import java.net.URI;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

class CampusAcademicClientTest {
    @Test
    void encodesSubjectAndDistinguishesMissingBindingsFromServiceFailures() {
        var outgoing = RestClient.builder();
        var server = MockRestServiceServer.bindTo(outgoing).build();
        var client = new CampusAcademicClient(URI.create("https://campus.invalid"), outgoing.build());
        var path = "https://campus.invalid/api/v1/internal/academic/enrollment/student-binding?username=a%2Bb%26c";
        server.expect(requestTo(path)).andRespond(withSuccess("""
                {"code":"OK","data":{"studentId":23}}
                """, MediaType.APPLICATION_JSON));
        server.expect(requestTo(path)).andRespond(withStatus(HttpStatus.NOT_FOUND).contentType(MediaType.APPLICATION_JSON)
                .body("{\"code\":\"COMMON_404\"}"));
        server.expect(requestTo(path)).andRespond(withStatus(HttpStatus.NOT_FOUND));
        server.expect(requestTo(path)).andRespond(withStatus(HttpStatus.FORBIDDEN));
        for (var invalid : List.of("{}", "{\"code\":\"OK\",\"data\":{\"studentId\":0}}")) {
            server.expect(requestTo(path)).andRespond(withSuccess(invalid, MediaType.APPLICATION_JSON));
        }
        assertThat(client.findStudentId("a+b&c")).hasValue(23);
        assertThat(client.findStudentId("a+b&c")).isEmpty();
        for (int index = 0; index < 4; index++) {
            assertThatThrownBy(() -> client.findStudentId("a+b&c")).isInstanceOfSatisfying(BusinessException.class,
                    e -> assertThat(e.errorCode()).isEqualTo(ErrorCode.ENROLLMENT_ACADEMIC_DATA_UNAVAILABLE));
        }
        server.verify();
    }
}
