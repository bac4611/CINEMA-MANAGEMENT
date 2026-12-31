package com.cinema.management.service.announcement;

import com.cinema.management.model.entity.announcement.Announcement;
import com.cinema.management.repository.announcement.AnnouncementRepository;
import com.cinema.management.util.Vietnam;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.locks.ReentrantLock;

/** What the bell on every page shows. Read from the database at most once a minute, however many visitors there are. */
@Component
public class AnnouncementBoard {
    private static final Logger log = LoggerFactory.getLogger(AnnouncementBoard.class);
    private static final Limit LATEST = Limit.of(10);
    private static final long LIFETIME = Duration.ofMinutes(1).toNanos();

    public record Item(int id, String title, String body, String linkPath, String linkLabel, String publishedAt) { }
    private record Snapshot(List<Item> items, long loadedAt) { }

    private final AnnouncementRepository announcements;
    private final AnnouncementTables tables;
    private final ReentrantLock loading = new ReentrantLock();
    private volatile Snapshot snapshot;

    public AnnouncementBoard(AnnouncementRepository announcements, AnnouncementTables tables) {
        this.announcements = announcements;
        this.tables = tables;
    }

    public List<Item> latest() {
        Snapshot current = snapshot;
        if (current != null && System.nanoTime() - current.loadedAt() < LIFETIME) return current.items();
        if (!tables.isPresent()) return List.of();
        // One visitor loads it; the others are shown what is known so far.
        if (!loading.tryLock()) return current == null ? List.of() : current.items();
        try {
            List<Item> items = announcements.findOnWeb(Vietnam.today(), LATEST).stream().map(AnnouncementBoard::item).toList();
            snapshot = new Snapshot(items, System.nanoTime());
            return items;
        } catch (RuntimeException exception) {
            log.warn("Could not read the announcements ({})", exception.getClass().getSimpleName());
            List<Item> known = current == null ? List.of() : current.items();
            snapshot = new Snapshot(known, System.nanoTime());
            return known;
        } finally {
            loading.unlock();
        }
    }

    /** After a change; other servers follow within a minute. */
    public void refresh() { snapshot = null; }

    private static Item item(Announcement value) {
        return new Item(value.getAnnouncementId(), value.getTitle(), value.getBody(), value.getLinkPath(),
                value.getLinkLabel(), Vietnam.moment(value.getPublishedAtUtc()));
    }
}
