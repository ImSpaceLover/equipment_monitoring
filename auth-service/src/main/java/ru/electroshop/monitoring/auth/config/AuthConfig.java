package ru.electroshop.monitoring.auth.config;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import ru.electroshop.monitoring.common.kafka.Topics;

/**
 * Security for the servlet API comes from common (ServletSecurityAutoConfiguration: JWT filter, @PreAuthorize,
 * /api/auth/login and /api/auth/refresh public).
 */
@Configuration
public class AuthConfig {
    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    /** Makes sure the topic exists before the audit listener subscribes (no-op if kafka-init created it). */
    @Bean
    public NewTopic auditTopic() {
        return TopicBuilder.name(Topics.AUDIT).partitions(1).replicas(1).build();
    }
}
