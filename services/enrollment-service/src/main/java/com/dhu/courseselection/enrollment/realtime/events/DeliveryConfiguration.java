package com.dhu.courseselection.enrollment.realtime.events;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.zaxxer.hikari.HikariDataSource;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.kafka.DefaultKafkaConsumerFactoryCustomizer;
import org.springframework.boot.autoconfigure.kafka.DefaultKafkaProducerFactoryCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.annotation.EnableKafka;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.ContainerProperties;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.util.backoff.FixedBackOff;

@Configuration(proxyBeanMethods = false)
@EnableKafka
@EnableScheduling
@ConditionalOnProperty(name = "enrollment.realtime.enabled", havingValue = "true")
class DeliveryConfiguration {
    @Bean(destroyMethod = "close")
    HikariDataSource realtimeDataSource(@Value("${enrollment.realtime.jdbc-url}") String jdbcUrl,
            @Value("${enrollment.realtime.username}") String username,
            @Value("${enrollment.realtime.password:}") String password,
            @Value("${enrollment.realtime.pool-size:12}") int poolSize) {
        HikariDataSource source = new HikariDataSource();
        source.setPoolName("enrollment-realtime");
        source.setJdbcUrl(jdbcUrl);
        source.setUsername(username);
        source.setPassword(password);
        source.setMaximumPoolSize(poolSize);
        source.setConnectionTimeout(Duration.ofSeconds(5).toMillis());
        return source;
    }

    @Bean
    DeliveryStore deliveryStore(HikariDataSource realtimeDataSource, ObjectMapper mapper) {
        DeliveryStore.migrate(realtimeDataSource);
        return new DeliveryStore(realtimeDataSource,mapper);
    }

    @Bean
    DefaultKafkaProducerFactoryCustomizer realtimeProducerDurability() {
        return factory -> factory.updateConfigs(Map.of(
                ProducerConfig.ACKS_CONFIG,"all",
                ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG,true,
                ProducerConfig.MAX_BLOCK_MS_CONFIG,3000));
    }

    @Bean
    DefaultKafkaConsumerFactoryCustomizer realtimeConsumerOffsets() {
        return factory -> factory.updateConfigs(Map.of(
                ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false,
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest"));
    }

    @Bean
    ConcurrentKafkaListenerContainerFactory<Object,Object> realtimeConsumer(
            ConsumerFactory<Object,Object> consumers, KafkaTemplate<Object,Object> producer,
            @Value("${enrollment.realtime.topic:enrollment.realtime.v1}") String topic) {
        var factory = listenerFactory(consumers);
        factory.setBatchListener(true);
        factory.getContainerProperties().setAckMode(ContainerProperties.AckMode.BATCH);
        factory.setCommonErrorHandler(new DefaultErrorHandler((record, cause) -> {
            try {
                // Advance the source offset only after the broker acknowledges the dead letter.
                producer.send(topic + ".DLT",record.key(),record.value()).get(5,TimeUnit.SECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Dead-letter delivery interrupted");
            } catch (Exception ex) {
                throw new IllegalStateException("Dead-letter delivery unconfirmed");
            }
        },new FixedBackOff(500,3)));
        return factory;
    }

    @Bean
    ConcurrentKafkaListenerContainerFactory<Object,Object> realtimeRepairConsumer(ConsumerFactory<Object,Object> consumers) {
        var factory = listenerFactory(consumers);
        // If the repair database is unavailable, retain the DLT offset until archival succeeds.
        factory.setCommonErrorHandler(new DefaultErrorHandler(new FixedBackOff(3000,FixedBackOff.UNLIMITED_ATTEMPTS)));
        return factory;
    }

    private ConcurrentKafkaListenerContainerFactory<Object,Object> listenerFactory(ConsumerFactory<Object,Object> consumers) {
        var factory = new ConcurrentKafkaListenerContainerFactory<Object,Object>();
        factory.setConsumerFactory(consumers);
        factory.getContainerProperties().setAckMode(ContainerProperties.AckMode.RECORD);
        return factory;
    }
}
