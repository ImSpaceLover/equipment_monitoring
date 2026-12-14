package ru.electroshop.monitoring.common.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;

import java.time.Duration;

/** Registers JwtService from property jwt.secret (defaults to env JWT_SECRET) and jwt.ttl-hours (default 8). */
@AutoConfiguration
@ConditionalOnClass(name = "io.jsonwebtoken.Jwts")
public class JwtAutoConfiguration {
    @Bean
    @ConditionalOnMissingBean
    public JwtService jwtService(@Value("${jwt.secret:${JWT_SECRET}}") String signingKey,
                                 @Value("${jwt.ttl-hours:8}") long ttlHours) {
        return new JwtService(signingKey, Duration.ofHours(ttlHours));
    }
}
