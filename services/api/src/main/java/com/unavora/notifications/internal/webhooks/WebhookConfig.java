package com.unavora.notifications.internal.webhooks;

import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
class WebhookConfig {
    /** Production: AWS signing certificates. Tests replace this bean with a local key pair. */
    @Bean
    @ConditionalOnMissingBean
    SnsMessageVerifier snsMessageVerifier() { return new SnsMessageVerifier(SnsMessageVerifier.awsCertificates()); }
}
