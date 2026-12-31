package com.cinema.management.service;

import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.InvalidDataAccessResourceUsageException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** New tables are created at start, if the database login may do that. Until then their feature stays off. */
public abstract class ManualTable {
    private final Logger log = LoggerFactory.getLogger(getClass());
    private final String name;
    private final String script;
    private final String consequence;
    private final Runnable probe;
    private final TransactionTemplate reading;
    private volatile boolean present = true;
    private volatile boolean confirmed;

    protected ManualTable(String name, String script, String consequence, Runnable probe,
                          PlatformTransactionManager transactions) {
        this.name = name;
        this.script = script;
        this.consequence = consequence;
        this.probe = probe;
        this.reading = new TransactionTemplate(transactions);
        this.reading.setReadOnly(true);
    }

    public boolean isPresent() { return present; }

    /** Notices the table within a minute of its creation, without a restart. */
    @PostConstruct
    @Scheduled(initialDelayString = "PT1M", fixedDelayString = "PT1M")
    public void check() {
        if (confirmed) return;
        try {
            reading.executeWithoutResult(status -> probe.run());
            if (!present) log.info("{} has been created.", name);
            present = true;
            confirmed = true;
        } catch (InvalidDataAccessResourceUsageException missing) {
            if (present) {
                log.error("{} is missing, so {}. The migration {} did not run on this database.", name, consequence, script);
            }
            present = false;
        } catch (RuntimeException unavailable) {
            log.warn("Could not look for {} ({})", name, unavailable.getClass().getSimpleName());
        }
    }
}
