package com.cinema.management.config;

import org.flywaydb.core.api.FlywayException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.flyway.autoconfigure.FlywayMigrationStrategy;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.sql.SQLException;
import java.util.Set;

/**
 * A broken script stops the start, so the deployment goes back to the previous version. Only a login that may not
 * create tables does not: features whose tables are missing stay off (see ManualTable) and the website keeps working.
 */
@Configuration
public class DatabaseMigrationConfiguration {
    private static final Logger log = LoggerFactory.getLogger(DatabaseMigrationConfiguration.class);
    /** SQL Server: no permission on an object, to create a table, or to use the schema. */
    private static final Set<Integer> NOT_PERMITTED = Set.of(229, 262, 2760);

    @Bean
    FlywayMigrationStrategy migrateWhenPermitted() {
        return flyway -> {
            try {
                flyway.migrate();
            } catch (FlywayException exception) {
                if (!isNotPermitted(exception)) throw exception;
                log.error("The database login may not create tables, so new tables are missing and their features stay off. "
                        + "Grant it CREATE TABLE and ALTER, REFERENCES ON SCHEMA::dbo, or set SPRING_FLYWAY_USER and "
                        + "SPRING_FLYWAY_PASSWORD to a login that may, and restart. {}", exception.getMessage());
            }
        };
    }

    static boolean isNotPermitted(Throwable exception) {
        for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sql && NOT_PERMITTED.contains(sql.getErrorCode())) return true;
        }
        return false;
    }
}
