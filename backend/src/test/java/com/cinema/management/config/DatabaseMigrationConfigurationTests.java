package com.cinema.management.config;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.sql.SQLException;
import java.util.HashSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DatabaseMigrationConfigurationTests {
    private final Flyway flyway = mock(Flyway.class);

    @Test
    void theWebsiteStartsWhenTheLoginMayNotCreateTablesButNotAfterABrokenScript() {
        var strategy = new DatabaseMigrationConfiguration().migrateWhenPermitted();
        when(flyway.migrate()).thenThrow(failure(262));
        assertDoesNotThrow(() -> strategy.migrate(flyway));
        doThrow(failure(102)).when(flyway).migrate();
        assertThrows(FlywayException.class, () -> strategy.migrate(flyway));
        doThrow(new FlywayException("checksum mismatch")).when(flyway).migrate();
        assertThrows(FlywayException.class, () -> strategy.migrate(flyway));
    }

    @Test
    void scriptsHaveTheirOwnVersionAndStayInTheConnectedDatabase() throws Exception {
        try (var files = Files.list(Path.of("src/main/resources/db/migration"))) {
            List<Path> scripts = files.toList();
            assertFalse(scripts.isEmpty());
            var versions = new HashSet<String>();
            for (Path script : scripts) {
                String name = script.getFileName().toString();
                assertTrue(name.matches("V\\d{8}(\\.\\d+)?__[a-z0-9_]+\\.sql"), name);
                assertTrue(versions.add(name.substring(0, name.indexOf("__"))), "Used twice: " + name);
                assertFalse(Files.readString(script, StandardCharsets.UTF_8).matches("(?ism).*^\\s*USE\\s.*"),
                        name + " must not switch to another database");
            }
        }
    }

    private static FlywayException failure(int code) {
        return new FlywayException("failed", new SQLException("x", "S0001", code));
    }
}
