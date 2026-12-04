package io.github.nabehhq.nabeh.web;

import org.junit.jupiter.api.Test;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistration;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.ViewControllerRegistration;
import org.springframework.web.servlet.config.annotation.ViewControllerRegistry;

import io.github.nabehhq.nabeh.properties.NabehProperties;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class NabehWebMvcConfigurerTest {

    @Test
    void configuresStaticResourcesAndViewController() {
        NabehProperties properties = new NabehProperties();
        properties.getWeb().setPath("/nabeh");

        NabehWebMvcConfigurer configurer = new NabehWebMvcConfigurer(properties);

        ResourceHandlerRegistry resourceRegistry = mock(ResourceHandlerRegistry.class);
        ResourceHandlerRegistration registration = mock(ResourceHandlerRegistration.class);
        when(resourceRegistry.addResourceHandler(anyString())).thenReturn(registration);

        configurer.addResourceHandlers(resourceRegistry);
        verify(resourceRegistry).addResourceHandler("/nabeh/**");
        verify(registration).addResourceLocations("classpath:/META-INF/resources/nabeh/");

        ViewControllerRegistry viewRegistry = mock(ViewControllerRegistry.class);
        ViewControllerRegistration viewRegistration = mock(ViewControllerRegistration.class);
        when(viewRegistry.addViewController(anyString())).thenReturn(viewRegistration);

        configurer.addViewControllers(viewRegistry);
        verify(viewRegistry).addViewController("/nabeh");
        verify(viewRegistry).addViewController("/nabeh/");
        verify(viewRegistration, times(2)).setViewName("forward:/nabeh/index.html");
    }
}
