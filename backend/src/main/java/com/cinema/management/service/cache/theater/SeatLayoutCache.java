package com.cinema.management.service.cache.theater;

import com.cinema.management.repository.theater.SeatRepository;
import com.cinema.management.repository.theater.projection.SeatLayoutData;
import com.cinema.management.service.cache.PublicReadCache;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.cache.Cache;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
public class SeatLayoutCache {
    private final SeatRepository seats;
    private final PublicReadCache<LayoutSnapshot> cache;

    public SeatLayoutCache(SeatRepository seats, @Qualifier("seatLayoutStore") Cache store) {
        this.seats = seats;
        this.cache = new PublicReadCache<>(store, LayoutSnapshot.class);
    }

    @Transactional(readOnly = true)
    public List<SeatLayoutData> getLayout(int roomId) {
        return cache.get(roomId, () -> new LayoutSnapshot(seats.findLayoutWithPricing(roomId))).rows();
    }

    /** Call after changing room seats; price multiplier changes affect every room. */
    public void evictAfterCommit(int roomId) { cache.evictAfterCommit(roomId); }
    public void evictAllAfterCommit() { cache.clearAfterCommit(); }

    public record LayoutSnapshot(List<SeatLayoutData> rows) {
        public LayoutSnapshot { rows = List.copyOf(rows); }
    }
}
