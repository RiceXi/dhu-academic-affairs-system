package com.dhu.courseselection.campus.academic;

import com.dhu.courseselection.common.api.BusinessException;
import com.dhu.courseselection.common.api.ErrorCode;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TimetableEnrollmentClientTest {
    @Test
    void readsTheConfirmedIdsWithTheCallingTokenAndDoesNotFollowRedirects() throws Exception {
        var authorization = new AtomicReference<String>();
        var redirect = new AtomicBoolean();
        var redirectVisited = new AtomicBoolean();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v1/enrollment/me/teaching-classes", exchange -> {
            try (exchange) {
                authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
                if (redirect.get()) {
                    exchange.getResponseHeaders().set("Location", "/redirected");
                    exchange.sendResponseHeaders(307, -1);
                    return;
                }
                byte[] body = "{\"code\":\"OK\",\"data\":{\"teachingClassIds\":[9007199254740993]}}"
                        .getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            }
        });
        server.createContext("/redirected", exchange -> {
            try (exchange) {
                redirectVisited.set(true);
                exchange.sendResponseHeaders(200, -1);
            }
        });
        server.start();
        try {
            var client = new TimetableEnrollmentClient(RestClient.builder(),
                    "http://127.0.0.1:" + server.getAddress().getPort());
            assertThat(client.confirmedClasses("fixture-token")).containsExactly(9007199254740993L);
            assertThat(authorization.get()).isEqualTo("Bearer fixture-token");

            redirect.set(true);
            assertThatThrownBy(() -> client.confirmedClasses("fixture-token"))
                    .isInstanceOfSatisfying(BusinessException.class,
                            error -> assertThat(error.errorCode()).isEqualTo(ErrorCode.ENROLLMENT_UNAVAILABLE));
            assertThat(redirectVisited.get()).isFalse();
        } finally {
            server.stop(0);
        }
    }
}
