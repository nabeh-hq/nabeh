package io.github.nabehhq.nabeh.server.controller;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import io.github.nabehhq.nabeh.core.i18n.LocaleRegistry;

/**
 * Registers {@link LoginLocaleInterceptor} on the login and login-error routes only.
 */
@Configuration
public class NabehLoginWebMvcConfig implements WebMvcConfigurer {

    private final LocaleRegistry localeRegistry;
    private final String normalizedWebPath;
    private final boolean cookieSecure;

    public NabehLoginWebMvcConfig(LocaleRegistry localeRegistry, @Value("${nabeh.web.path:/nabeh}") String webPath,
            @Value("${server.servlet.session.cookie.secure:false}") boolean cookieSecure) {
        this.localeRegistry = localeRegistry;
        this.normalizedWebPath = LoginLocaleInterceptor.normalizeWebPath(webPath);
        this.cookieSecure = cookieSecure;
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        LoginLocaleInterceptor interceptor = new LoginLocaleInterceptor(localeRegistry, normalizedWebPath,
                cookieSecure);
        registry.addInterceptor(interceptor).addPathPatterns(normalizedWebPath + "/login",
                normalizedWebPath + "/login-error");
    }
}
