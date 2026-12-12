package com.livingdocs.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.*;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;

/** API-068 cannot acknowledge eligible work before receipt/occurrence/outbox atomic admission exists. */
@Configuration(proxyBeanMethods=false)
@ConditionalOnProperty(name = "livingdocs.webhook.admission.enabled", havingValue = "false", matchIfMissing = true)
public class WebhookDisabledConfiguration {
    @Bean @Order(-2)
    SecurityFilterChain disabledWebhook(HttpSecurity http, com.livingdocs.exception.RepositoryConnectionProblems problems) throws Exception {
        return http.securityMatcher("/integrations/github/webhooks", "/integrations/github/webhooks/**")
                .csrf(c->c.disable()).requestCache(c->c.disable())
                .authorizeHttpRequests(a->a.anyRequest().denyAll())
                .exceptionHandling(e->e.authenticationEntryPoint((q,r,x)->problems.write(com.livingdocs.model.RepositoryConnectionError.WEBHOOK_INGRESS_DISABLED,q,r))
                        .accessDeniedHandler((q,r,x)->problems.write(com.livingdocs.model.RepositoryConnectionError.WEBHOOK_INGRESS_DISABLED,q,r))).build();
    }
}
