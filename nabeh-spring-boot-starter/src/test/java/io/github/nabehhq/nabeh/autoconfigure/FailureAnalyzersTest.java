package io.github.nabehhq.nabeh.autoconfigure;

import java.sql.SQLException;

import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.beans.factory.NoUniqueBeanDefinitionException;
import org.springframework.boot.diagnostics.FailureAnalysis;

import com.zaxxer.hikari.pool.HikariPool.PoolInitializationException;

import io.github.nabehhq.nabeh.api.SemanticLayerException;

import static org.assertj.core.api.Assertions.assertThat;

class FailureAnalyzersTest {

    @Test
    void missingSemanticFileAnalyzerAnalyzesCorrectly() {
        var analyzer = new MissingSemanticFileFailureAnalyzer();
        var ex = new SemanticLayerException(
                "Configured semantic layer file does not exist at location: classpath:missing.yaml");
        FailureAnalysis analysis = analyzer.analyze(ex);

        assertThat(analysis).isNotNull();
        assertThat(analysis.getDescription()).contains("missing.yaml");
        assertThat(analysis.getAction()).contains("nabeh.semantic.files");
    }

    @Test
    void ambiguousChatModelAnalyzerAnalyzesCorrectly() {
        var analyzer = new AmbiguousChatModelFailureAnalyzer();
        var ex = new NoUniqueBeanDefinitionException(ChatModel.class, 2, "Multiple ChatModel beans found");
        FailureAnalysis analysis = analyzer.analyze(ex);

        assertThat(analysis).isNotNull();
        assertThat(analysis.getDescription()).contains("Multiple ChatModel beans");
        assertThat(analysis.getAction()).contains("@NabehChatModel");
    }

    @Test
    void noChatModelAnalyzerAnalyzesCorrectly() {
        var analyzer = new NoChatModelFailureAnalyzer();
        var ex = new NoSuchBeanDefinitionException(ChatModel.class, "No ChatModel bean found");
        FailureAnalysis analysis = analyzer.analyze(ex);

        assertThat(analysis).isNotNull();
        assertThat(analysis.getDescription()).contains("Nabeh requires a Spring AI ChatModel");
        assertThat(analysis.getAction()).contains("spring-ai-starter-model-ollama");
    }

    @Test
    void databaseConnectionFailureAnalyzerAnalyzesCorrectly() {
        var analyzer = new DatabaseConnectionFailureAnalyzer();
        var cause = new PoolInitializationException(new SQLException("Connection refused: connect"));
        FailureAnalysis analysis = analyzer.analyze(cause);

        assertThat(analysis).isNotNull();
        assertThat(analysis.getDescription()).contains("failed to initialize the dedicated read-only DataSource pool");
        assertThat(analysis.getAction()).contains("nabeh.datasource.url");
    }
}
