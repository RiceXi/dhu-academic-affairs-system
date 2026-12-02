package com.dhu.courseselection.enrollment.api;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.matchesPattern;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class EnrollmentPingControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    void returnsUnifiedResponseAndTraceHeader() throws Exception {
        mockMvc.perform(get("/api/v1/enrollment/ping"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Trace-Id", matchesPattern("[a-f0-9]{32}")))
                .andExpect(jsonPath("$.code").value("OK"))
                .andExpect(jsonPath("$.data.service").value("enrollment-service"))
                .andExpect(jsonPath("$.traceId").isNotEmpty());
    }

    @Test
    void preservesIncomingTraceId() throws Exception {
        mockMvc.perform(get("/api/v1/enrollment/ping").header("X-Trace-Id", "client-trace-123"))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Trace-Id", "client-trace-123"))
                .andExpect(jsonPath("$.traceId").value("client-trace-123"));
    }

    @Test
    void exposesPrometheusMetrics() throws Exception {
        mockMvc.perform(get("/api/v1/enrollment/ping"))
                .andExpect(status().isOk());
        mockMvc.perform(get("/actuator/prometheus"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("jvm_memory_used_bytes")))
                .andExpect(content().string(containsString("http_server_requests_seconds_bucket")));
    }
}
