package com.dhu.courseselection.enrollment.selection.academic;

import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class FirstRoundAcademicConfiguration {
    @Bean
    @ConditionalOnProperty(name = "enrollment.first-round.academic-base-url")
    CampusAcademicClient campusAcademicClient(@Value("${enrollment.first-round.academic-base-url}") String url,
            @Value("${enrollment.first-round.academic-token}") String token) {
        return new CampusAcademicClient(url, token);
    }

    @Bean
    @ConditionalOnProperty(name = "enrollment.first-round.jdbc-url")
    JdbcAcademicSnapshots academicSnapshots(@Qualifier("firstRoundDataSource") DataSource source) {
        return new JdbcAcademicSnapshots(source);
    }
}
