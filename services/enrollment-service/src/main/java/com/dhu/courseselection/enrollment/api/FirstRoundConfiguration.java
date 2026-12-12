package com.dhu.courseselection.enrollment.api;

import com.dhu.courseselection.common.api.ApiResponse;
import com.dhu.courseselection.common.api.ErrorCode;
import com.dhu.courseselection.common.web.TraceIdFilter;
import com.dhu.courseselection.enrollment.selection.AcademicEligibility;
import com.dhu.courseselection.enrollment.selection.FirstRoundIntents;
import com.dhu.courseselection.enrollment.selection.IntentStore;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.web.SecurityFilterChain;

import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.springframework.http.HttpMethod;

import static org.springframework.security.authorization.AuthorityAuthorizationManager.hasAuthority;
import static org.springframework.security.authorization.AuthorizationManagers.allOf;

@Configuration(proxyBeanMethods = false)
class FirstRoundConfiguration {
    @Bean
    FilterRegistrationBean<TraceIdFilter> enrollmentTraceFilter(TraceIdFilter filter) {
        var registration = new FilterRegistrationBean<>(filter);
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
        return registration;
    }

    @Bean
    @ConditionalOnProperty(name = "enrollment.first-round.enabled", havingValue = "true")
    FirstRoundIntents firstRoundIntents(AcademicEligibility eligibility, IntentStore store) {
        return new FirstRoundIntents(Clock.systemUTC(), eligibility, store);
    }

    @Bean
    SecurityFilterChain enrollmentSecurity(HttpSecurity http, ObjectMapper json,
            @Value("${enrollment.first-round.enabled:false}") boolean firstRound,
            @Value("${enrollment.realtime.enabled:false}") boolean realtime,
            @Value("${JWT_SECRET:}") String secret,
            @Value("${JWT_ISSUER:dhu-course-selection}") String issuer) throws Exception {
        List<String> routes = new ArrayList<>();
        if (firstRound) {
            routes.add(FirstRoundSubmissionController.PATH);
            routes.add(FirstRoundSubmissionController.PATH + "/**");
            routes.add("/api/v1/enrollment/first-rounds");
            routes.add("/api/v1/enrollment/first-rounds/**");
            routes.add("/api/v1/admin/enrollment/first-rounds/**");
        }
        if (realtime) {
            routes.addAll(List.of("/api/v1/enrollment/registrations", "/api/v1/enrollment/withdrawals",
                    "/api/v1/enrollment/waitlist", "/api/v1/enrollment/waitlist/**", "/api/v1/enrollment/requests/**",
                    "/api/v1/admin/enrollment/classes/**", ConfirmedEnrollmentController.PATH,
                    "/api/v1/enrollment/realtime-rounds"));
        }
        if (routes.isEmpty()) {
            return http.securityMatcher(request -> false).build();
        }
        byte[] key = secret.getBytes(StandardCharsets.UTF_8);
        if (key.length < 32 || issuer.isBlank()) {
            throw new IllegalStateException("Configure JWT_SECRET and JWT_ISSUER before enabling enrollment");
        }
        var decoder = NimbusJwtDecoder.withSecretKey(new SecretKeySpec(key, "HmacSHA256"))
                .macAlgorithm(MacAlgorithm.HS256).build();
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(JwtValidators.createDefaultWithIssuer(issuer),
                new JwtClaimValidator<String>("sub", sub -> sub != null && !sub.isBlank() && sub.length() <= 128),
                new JwtClaimValidator<Instant>("exp", exp -> exp != null)));
        var grants = new JwtGrantedAuthoritiesConverter();
        grants.setAuthoritiesClaimName("authorities");
        grants.setAuthorityPrefix("");
        var converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(grants);

        return http.securityMatcher(routes.toArray(String[]::new))
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.POST, "/api/v1/admin/enrollment/first-rounds/**")
                        .access(allOf(hasAuthority("ROLE_ADMIN"), hasAuthority("enrollment:write")))
                        .requestMatchers("/api/v1/admin/enrollment/first-rounds/**", "/api/v1/admin/enrollment/classes/**")
                        .access(allOf(hasAuthority("ROLE_ADMIN"), hasAuthority("enrollment:read")))
                        .requestMatchers(HttpMethod.GET, "/api/v1/enrollment/**")
                        .access(allOf(hasAuthority("ROLE_STUDENT"), hasAuthority("enrollment:read")))
                        .anyRequest().access(allOf(
                        hasAuthority("ROLE_STUDENT"), hasAuthority("enrollment:write"))))
                .oauth2ResourceServer(oauth -> oauth.jwt(jwt -> jwt.decoder(decoder).jwtAuthenticationConverter(converter))
                        .authenticationEntryPoint((req, res, ex) -> error(json, res, ErrorCode.UNAUTHORIZED)))
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((req, res, ex) -> error(json, res, ErrorCode.UNAUTHORIZED))
                        .accessDeniedHandler((req, res, ex) -> error(json, res, ErrorCode.FORBIDDEN)))
                .build();
    }

    private static void error(ObjectMapper json, HttpServletResponse response, ErrorCode code) throws IOException {
        response.setStatus(code.httpStatus());
        response.setContentType("application/json");
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        json.writeValue(response.getOutputStream(),
                ApiResponse.error(code, code.defaultMessage(), TraceIdFilter.currentTraceId()));
    }
}
