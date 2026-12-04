package io.github.nabehhq.nabeh.server.security;

import java.util.List;

import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;

import io.github.nabehhq.nabeh.server.config.NabehAuthProperties;

/**
 * Local form-login user store.
 * <p>
 * The {@link UserDetailsService} is always registered (even in OIDC mode, where the list may be empty) so Spring Boot
 * never falls back to generating a random {@code user} account. With an empty list local login simply cannot succeed,
 * which is the intended state for an IdP-only deployment.
 */
@Configuration
public class NabehUserDetailsConfig {

    @Bean
    @ConditionalOnMissingBean(UserDetailsService.class)
    public UserDetailsService nabehUserDetailsService(NabehAuthProperties props) {
        List<UserDetails> users = props.getLocal().getUsers().stream()
                .map(u -> User.withUsername(u.getUsername()).password(u.getPassword()) // {bcrypt}$2a$... / {argon2}$...
                                                                                       // etc.
                        .roles(u.getRoles().toArray(String[]::new)).build())
                .toList();
        return new InMemoryUserDetailsManager(users);
    }

    /**
     * {@code DelegatingPasswordEncoder} understands the {@code {bcrypt}} prefix in
     * {@code nabeh.security.auth.local.users[].password}, so hashes can be upgraded (bcrypt -> argon2) without touching
     * Java code.
     */
    @Bean
    @ConditionalOnMissingBean
    public PasswordEncoder passwordEncoder() {
        return PasswordEncoderFactories.createDelegatingPasswordEncoder();
    }
}
