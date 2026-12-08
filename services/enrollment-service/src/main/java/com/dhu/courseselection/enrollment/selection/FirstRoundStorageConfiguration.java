package com.dhu.courseselection.enrollment.selection;

import com.zaxxer.hikari.HikariDataSource;
import java.time.Clock;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "enrollment.first-round.jdbc-url")
class FirstRoundStorageConfiguration {
    @Bean(destroyMethod = "close")
    HikariDataSource firstRoundDataSource(@Value("${enrollment.first-round.jdbc-url}") String url,
            @Value("${enrollment.first-round.username}") String username,
            @Value("${enrollment.first-round.password:}") String password) {
        var source = new HikariDataSource();
        source.setPoolName("enrollment-first-round");
        source.setJdbcUrl(url);
        source.setUsername(username);
        source.setPassword(password);
        return source;
    }

    @Bean
    JdbcFirstRoundStore firstRoundStore(@Qualifier("firstRoundDataSource") DataSource source) {
        JdbcFirstRoundStore.migrate(source);
        return new JdbcFirstRoundStore(source, Clock.systemUTC());
    }
}
