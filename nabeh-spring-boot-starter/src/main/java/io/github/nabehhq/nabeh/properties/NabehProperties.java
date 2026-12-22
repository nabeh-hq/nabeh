package io.github.nabehhq.nabeh.properties;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Configuration properties for the Nabeh Text-to-SQL starter.
 */
@ConfigurationProperties(prefix = "nabeh")
public class NabehProperties {

    private boolean enabled = true;
    private final SemanticFiles semantic = new SemanticFiles();
    private final Datasource datasource = new Datasource();
    private final Ai ai = new Ai();
    private final Pipeline pipeline = new Pipeline();
    private final Query query = new Query();
    private final Answer answer = new Answer();
    private final Web web = new Web();
    private final Cache cache = new Cache();
    private final Memory memory = new Memory();
    private final Feedback feedback = new Feedback();
    private final Security security = new Security();
    private final SchemaLinking schemaLinking = new SchemaLinking();
    private final Persistence persistence = new Persistence();
    private final Guard guard = new Guard();
    private final Report report = new Report();
    private final Notification notification = new Notification();
    private final RunSql runSql = new RunSql();
    private final Audit audit = new Audit();
    private final ChatHistory chatHistory = new ChatHistory();
    private final Continuation continuation = new Continuation();
    private final Liquibase liquibase = new Liquibase();
    private final Otel otel = new Otel();
    private final I18n i18n = new I18n();

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public SemanticFiles getSemantic() {
        return semantic;
    }

    public Datasource getDatasource() {
        return datasource;
    }

    public Ai getAi() {
        return ai;
    }

    public Pipeline getPipeline() {
        return pipeline;
    }

    public Query getQuery() {
        return query;
    }

    public Answer getAnswer() {
        return answer;
    }

    public Web getWeb() {
        return web;
    }

    public Cache getCache() {
        return cache;
    }

    public Memory getMemory() {
        return memory;
    }

    public Feedback getFeedback() {
        return feedback;
    }

    public Security getSecurity() {
        return security;
    }

    public SchemaLinking getSchemaLinking() {
        return schemaLinking;
    }

    public Persistence getPersistence() {
        return persistence;
    }

    public Guard getGuard() {
        return guard;
    }

    public Report getReport() {
        return report;
    }

    public Notification getNotification() {
        return notification;
    }

    public RunSql getRunSql() {
        return runSql;
    }

    public Audit getAudit() {
        return audit;
    }

    public ChatHistory getChatHistory() {
        return chatHistory;
    }

    public Continuation getContinuation() {
        return continuation;
    }

    public Liquibase getLiquibase() {
        return liquibase;
    }

    public Otel getOtel() {
        return otel;
    }

    public I18n getI18n() {
        return i18n;
    }
}
