package com.cinema.management.config;

import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.servlet.resource.ResourceUrlProvider;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:request_overhead;MODE=MSSQLServer;DB_CLOSE_DELAY=-1",
        "spring.web.resources.chain.enabled=true",
        "spring.web.resources.chain.strategy.content.enabled=true",
        "spring.web.resources.chain.strategy.content.paths=/css/**,/js/**"
})
@AutoConfigureMockMvc
class RequestOverheadIntegrationTests {
    @Autowired private DataSource dataSource;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private PlatformTransactionManager transactions;
    @Autowired private MockMvc mvc;
    @MockitoSpyBean(name = "mvcResourceUrlProvider") private ResourceUrlProvider assets;

    @Test
    void readOnlyTransactionTakesAConnectionOnlyWhenItRunsSql() throws SQLException {
        var pool = dataSource.unwrap(HikariDataSource.class).getHikariPoolMXBean();
        var readOnly = new TransactionTemplate(transactions);
        readOnly.setReadOnly(true);
        readOnly.executeWithoutResult(status -> {
            assertEquals(0, pool.getActiveConnections());
            jdbc.queryForObject("select 1", Integer.class);
            assertEquals(1, pool.getActiveConnections());
        });
        assertEquals(0, pool.getActiveConnections());
    }

    @Test
    void bookingTransactionsKeepSerializableIsolation() {
        var serializable = new TransactionTemplate(transactions);
        serializable.setIsolationLevel(TransactionDefinition.ISOLATION_SERIALIZABLE);
        Integer isolation = serializable.execute(status -> {
            jdbc.queryForObject("select 1", Integer.class);
            return jdbc.execute((Connection connection) ->
                    connection.unwrap(org.h2.jdbc.JdbcConnection.class).getTransactionIsolation());
        });
        assertEquals(Connection.TRANSACTION_SERIALIZABLE, isolation);
    }

    @Test
    void pageKeepsVersionedAssetsWithoutLookingUpPageLinks() throws Exception {
        String html = mvc.perform(get("/ticket-pricing")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertTrue(html.matches("(?s).*href=\"/css/site-[0-9a-f]{32}\\.css\".*"));
        assertTrue(html.matches("(?s).*src=\"/js/site-[0-9a-f]{32}\\.js\".*"));
        assertTrue(html.contains("href=\"/movies\""));
        assertTrue(html.contains("src=\"/images/common/cosmos.png\""));
        verify(assets, atLeastOnce()).getForLookupPath(argThat(path -> path.startsWith("/css/")));
        verify(assets, never()).getForLookupPath(argThat(path ->
                !path.startsWith("/css/") && !path.startsWith("/js/")));
    }
}
