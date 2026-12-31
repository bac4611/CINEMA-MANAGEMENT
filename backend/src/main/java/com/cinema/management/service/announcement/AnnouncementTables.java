package com.cinema.management.service.announcement;

import com.cinema.management.model.entity.announcement.AnnouncementRecipient;
import com.cinema.management.repository.announcement.*;
import com.cinema.management.service.ManualTable;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;

@Component
public class AnnouncementTables extends ManualTable {
    public AnnouncementTables(AnnouncementRepository announcements, AnnouncementRecipientRepository recipients,
                              MarketingConsentRepository consents, PlatformTransactionManager transactions) {
        super("A table for announcements", "20261231-add-announcements.sql", "announcements are switched off", () -> {
            announcements.existsById(0);
            recipients.existsById(new AnnouncementRecipient.Key(0, 0));
            consents.existsById(0);
        }, transactions);
    }
}
