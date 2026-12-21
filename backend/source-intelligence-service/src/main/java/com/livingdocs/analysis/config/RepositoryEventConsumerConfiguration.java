package com.livingdocs.analysis.config;

import io.micrometer.core.instrument.MeterRegistry;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.FixedBackOff;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "livingdocs.s03.consumer.enabled", havingValue = "true")
class RepositoryEventConsumerConfiguration {
    @Bean
    DefaultErrorHandler repositoryEventErrorHandler(MeterRegistry meters) {
        // Unknown infrastructure failures must keep the partition at the failed record.
        var handler = new DefaultErrorHandler(new FixedBackOff(2000, FixedBackOff.UNLIMITED_ATTEMPTS));
        handler.setClassifications(Map.of(), true);
        handler.setAckAfterHandle(false);
        handler.setRetryListeners((record, error, attempt) ->
                meters.counter("livingdocs.s03.kafka.admission.retries",
                        "topic", record.topic(), "partition", Integer.toString(record.partition())).increment());
        return handler;
    }
}
