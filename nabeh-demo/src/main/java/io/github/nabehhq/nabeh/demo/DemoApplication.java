package io.github.nabehhq.nabeh.demo;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Main Spring Boot 4 application for the Nabeh Text-to-SQL demo. Schema and seed data are applied by Liquibase against
 * MySQL. The query pipeline uses the read-only {@code nabeh_reader} account.
 */
@SpringBootApplication
public class DemoApplication {

    public static void main(String[] args) {
        SpringApplication.run(DemoApplication.class, args);
    }
}
