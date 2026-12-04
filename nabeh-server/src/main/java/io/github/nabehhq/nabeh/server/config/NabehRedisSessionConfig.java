package io.github.nabehhq.nabeh.server.config;

import java.time.Duration;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.core.session.SessionRegistry;
import org.springframework.session.config.SessionRepositoryCustomizer;
import org.springframework.session.data.redis.RedisIndexedSessionRepository;
import org.springframework.session.data.redis.config.ConfigureRedisAction;
import org.springframework.session.data.redis.config.annotation.web.http.EnableRedisIndexedHttpSession;
import org.springframework.session.security.SpringSessionBackedSessionRegistry;
import org.springframework.session.web.http.CookieSerializer;

/**
 * Cluster-wide {@code HttpSession} in Redis, so a login performed on one Nabeh replica is valid on every other one.
 * <p>
 * Without a shared store ({@code redis} or {@code jdbc}) the session lives in the memory of the Tomcat that created it.
 * Form login would bounce the user back to {@code /nabeh/login} whenever the load balancer picks another replica, and
 * an OIDC login would fail with {@code authorization_request_not_found} when the IdP callback lands on a replica that
 * never saw the redirect to the IdP.
 * <p>
 * Opt-in with {@code nabeh.session.store=redis}. The connection is Spring Boot's {@code RedisConnectionFactory}
 * ({@code spring.data.redis.*}), the same Redis the cache and conversation-memory stores use. Use
 * {@code nabeh.session.store=jdbc} to share sessions over the persistence database without Redis, or keep the default
 * ({@code memory}) for single-node deployments.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "nabeh.session.store", havingValue = "redis")
@EnableRedisIndexedHttpSession(redisNamespace = "nabeh:session")
public class NabehRedisSessionConfig {

    /** Same idle timeout the servlet container would apply ({@code server.servlet.session.timeout}). */
    @Bean
    SessionRepositoryCustomizer<RedisIndexedSessionRepository> nabehSessionTimeout(
            @Value("${server.servlet.session.timeout:30m}") Duration timeout) {
        return repository -> repository.setDefaultMaxInactiveInterval(timeout);
    }

    @Bean
    CookieSerializer nabehSessionCookieSerializer(
            @Value("${server.servlet.session.cookie.secure:false}") boolean secure) {
        return NabehSessionCookies.defaultSerializer(secure);
    }

    /**
     * Do not try to {@code CONFIG SET notify-keyspace-events} on startup: managed Redis (Elasticache, Azure,
     * Memorystore) rejects it and the application would fail to boot. Sessions still expire through Redis TTLs; only
     * the session-expired application event is lost unless the operator enables {@code notify-keyspace-events Egx}
     * themselves.
     */
    @Bean
    static ConfigureRedisAction configureRedisAction() {
        return ConfigureRedisAction.NO_OP;
    }

    /**
     * Makes {@code maximumSessions} count sessions across the whole cluster instead of per replica.
     */
    @Bean
    SessionRegistry nabehSessionRegistry(RedisIndexedSessionRepository repository) {
        return new SpringSessionBackedSessionRegistry<>(repository);
    }
}
