package com.dhu.courseselection.campus.security;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.DefaultOAuth2AuthenticatedPrincipal;
import org.springframework.security.oauth2.server.resource.introspection.BadOpaqueTokenException;
import org.springframework.security.web.SecurityFilterChain;

@Configuration(proxyBeanMethods = false)
class FirstRoundServiceSecurity {
    private static final String BASE = "/api/v1/internal/academic/enrollment";
    private static final String READ = "first-round:facts:read";

    @Bean
    @Order(1)
    SecurityFilterChain firstRoundFacts(HttpSecurity http, RestAuthenticationEntryPoint entry,
            RestAccessDeniedHandler denied, @Value("${enrollment.first-round.academic-token:}") String configured)
            throws Exception {
        if (!configured.isEmpty() && (configured.length() < 32 || !configured.matches("[A-Za-z0-9._~+/=-]+"))) {
            throw new IllegalArgumentException("Invalid first-round service credential configuration");
        }
        byte[] expected = configured.getBytes(StandardCharsets.US_ASCII);
        return http.securityMatcher(BASE + "/**")
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(a -> a.requestMatchers(HttpMethod.GET, BASE + "/student-binding",
                                BASE + "/terms/{termId}/teaching-classes/{teachingClassId}").hasAuthority(READ)
                        .anyRequest().denyAll())
                .oauth2ResourceServer(o -> o.opaqueToken(t -> t.introspector(token -> {
                            if (expected.length == 0 || !MessageDigest.isEqual(expected,
                                    token.getBytes(StandardCharsets.UTF_8))) {
                                throw new BadOpaqueTokenException("Invalid service credential");
                            }
                            return new DefaultOAuth2AuthenticatedPrincipal("first-round-service",
                                    Map.of("sub", "first-round-service"), List.of(new SimpleGrantedAuthority(READ)));
                        })).authenticationEntryPoint(entry).accessDeniedHandler(denied))
                .exceptionHandling(e -> e.authenticationEntryPoint(entry).accessDeniedHandler(denied))
                .build();
    }
}
