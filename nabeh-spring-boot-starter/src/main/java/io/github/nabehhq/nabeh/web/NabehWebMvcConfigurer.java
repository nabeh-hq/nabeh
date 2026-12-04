package io.github.nabehhq.nabeh.web;

import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.ViewControllerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import io.github.nabehhq.nabeh.properties.NabehProperties;

/**
 * WebMvc configuration that registers static resources and URL forwards for the Nabeh chat UI.
 */
public class NabehWebMvcConfigurer implements WebMvcConfigurer {

    private final NabehProperties properties;

    public NabehWebMvcConfigurer(NabehProperties properties) {
        this.properties = properties;
    }

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        String path = properties.getWeb().getPath();
        String prefix = path.endsWith("/") ? path : path + "/";
        registry.addResourceHandler(prefix + "**").addResourceLocations("classpath:/META-INF/resources/nabeh/");
    }

    @Override
    public void addViewControllers(ViewControllerRegistry registry) {
        String path = properties.getWeb().getPath();
        String normalized = path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
        registry.addViewController(normalized).setViewName("forward:" + normalized + "/index.html");
        registry.addViewController(normalized + "/").setViewName("forward:" + normalized + "/index.html");
    }
}
