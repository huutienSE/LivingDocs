package com.livingdocs.config;

import java.util.HashMap;
import java.util.Map;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.kafka.autoconfigure.KafkaProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Kafka producer and outbox relay scheduling configuration. Active only when livingdocs.outbox.enabled=true. */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(name = "livingdocs.outbox.enabled", havingValue = "true")
@EnableConfigurationProperties({OutboxRelayProperties.class, KafkaProperties.class})
public class OutboxKafkaConfiguration {

    @Bean
    KafkaAdmin kafkaAdmin(KafkaProperties kafkaProperties, OutboxRelayProperties properties) {
        KafkaAdmin admin = new KafkaAdmin(kafkaProperties.buildAdminProperties());
        admin.setAutoCreate(properties.isAutoCreateTopic());
        admin.setFatalIfBrokerNotAvailable(false);
        return admin;
    }

    @Bean
    ProducerFactory<String, String> outboxProducerFactory(
            KafkaProperties kafkaProperties,
            OutboxRelayProperties properties) {
        int sendTimeoutMs = (int) Math.min(Integer.MAX_VALUE, Math.max(1000L, properties.getSendTimeout().toMillis()));
        int requestTimeoutMs = Math.max(1000, sendTimeoutMs - 500);
        Map<String, Object> config = new HashMap<>(kafkaProperties.buildProducerProperties());
        config.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
        config.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, StringSerializer.class);
        config.put(ProducerConfig.ACKS_CONFIG, "all");
        config.put(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, true);
        config.put(ProducerConfig.RETRIES_CONFIG, 1);
        config.put(ProducerConfig.MAX_BLOCK_MS_CONFIG, sendTimeoutMs);
        config.put(ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG, requestTimeoutMs);
        config.put(ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, sendTimeoutMs);
        return new DefaultKafkaProducerFactory<>(config);
    }

    @Bean
    KafkaTemplate<String, String> outboxKafkaTemplate(ProducerFactory<String, String> outboxProducerFactory) {
        return new KafkaTemplate<>(outboxProducerFactory);
    }

    @Bean
    @ConditionalOnProperty(name = "livingdocs.outbox.auto-create-topic", havingValue = "true", matchIfMissing = true)
    NewTopic repositorySourceEventsTopic(OutboxRelayProperties properties) {
        return TopicBuilder.name(properties.getTopic())
                .partitions(properties.getPartitions())
                .replicas(properties.getReplicationFactor())
                .build();
    }
}
