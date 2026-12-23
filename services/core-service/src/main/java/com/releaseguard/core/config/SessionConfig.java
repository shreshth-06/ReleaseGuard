package com.releaseguard.core.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.session.config.SessionRepositoryCustomizer;
import org.springframework.session.data.redis.RedisSessionMapper;
import org.springframework.session.data.redis.RedisSessionRepository;

@Configuration
class SessionConfig {

    @Bean
    SessionRepositoryCustomizer<RedisSessionRepository> ignoreRemainsOfDeletedSessions() {
        var mapper = new RedisSessionMapper();
        return repository -> repository.setRedisSessionMapper((id, fields) ->
                fields.containsKey("creationTime") && fields.containsKey("lastAccessedTime")
                        && fields.containsKey("maxInactiveInterval") ? mapper.apply(id, fields) : null);
    }
}
