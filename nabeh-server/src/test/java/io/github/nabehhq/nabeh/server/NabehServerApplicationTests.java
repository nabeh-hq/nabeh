package io.github.nabehhq.nabeh.server;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;

@SpringBootTest
@TestPropertySource(properties = { "nabeh.enabled=false", "nabeh.report.enabled=false",
        "spring.autoconfigure.exclude=io.github.nabehhq.nabeh.autoconfigure.NabehAutoConfiguration,org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration,org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration,org.springframework.boot.jdbc.autoconfigure.JdbcTemplateAutoConfiguration,org.springframework.boot.data.jdbc.autoconfigure.DataJdbcAutoConfiguration,org.springframework.boot.liquibase.autoconfigure.LiquibaseAutoConfiguration,org.springframework.boot.health.autoconfigure.contributor.DataSourceHealthContributorAutoConfiguration" })
class NabehServerApplicationTests {
    @Test
    void contextLoads() {
    }
}
