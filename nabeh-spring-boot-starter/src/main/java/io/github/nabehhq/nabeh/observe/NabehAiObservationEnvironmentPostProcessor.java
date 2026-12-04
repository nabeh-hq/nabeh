package io.github.nabehhq.nabeh.observe;

import java.util.HashMap;
import java.util.Map;

import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

/**
 * Forces Spring AI prompt and completion logging off. Those texts are never an approved span key.
 */
public class NabehAiObservationEnvironmentPostProcessor implements EnvironmentPostProcessor, Ordered {

    static final String SOURCE = "nabehAiObservations";

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        Map<String, Object> values = new HashMap<>();
        values.put("spring.ai.chat.observations.log-prompt", "false");
        values.put("spring.ai.chat.observations.log-completion", "false");
        environment.getPropertySources().addFirst(new MapPropertySource(SOURCE, values));
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }
}
