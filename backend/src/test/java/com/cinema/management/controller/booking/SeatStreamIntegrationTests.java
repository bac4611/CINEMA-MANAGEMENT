package com.cinema.management.controller.booking;

import com.cinema.management.service.booking.BookingFixture;
import com.cinema.management.service.booking.BookingSession;
import com.cinema.management.service.booking.SeatStreams;
import com.cinema.management.service.booking.SeatNotifications;
import com.cinema.management.service.booking.SeatsChanged;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.*;
import org.springframework.web.context.WebApplicationContext;

import java.time.Duration;
import java.util.UUID;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import static org.springframework.test.web.servlet.setup.MockMvcBuilders.webAppContextSetup;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:live_seats;MODE=MSSQLServer;DB_CLOSE_DELAY=-1")
class SeatStreamIntegrationTests {
    @Autowired WebApplicationContext context;
    @Autowired MeterRegistry meters;
    private MockMvc mvc;
    private BookingFixture f;
    private MockHttpSession viewer;
    private UUID own;
    private int show;

    @BeforeEach
    void setUp() {
        mvc = webAppContextSetup(context).apply(springSecurity()).build();
        f = new BookingFixture(context);
        show = f.showtime.getShowtimeId();
        viewer = BookingFixture.session(f.customer);
        own = f.select(f.customer);
        viewer.setAttribute(BookingSession.HOLD_ID, own.toString());
        viewer.setAttribute(BookingSession.SHOWTIME_ID, show);
    }

    @AfterEach
    void cleanUp() {
        if (!viewer.isInvalid()) viewer.invalidate();
        await().atMost(Duration.ofSeconds(4)).until(() -> meters.get("cinema.seats.connections").gauge().value() == 0);
        f.deleteAll();
    }

    private ResultActions page(String path, int id) throws Exception {
        return mvc.perform(get("/booking/" + path).param("showtimeId", Integer.toString(id))
                .session(viewer).with(user(f.customer.getEmail()).roles("KhachHang")));
    }

    private MvcResult subscribe() throws Exception {
        return page("seat-events", show).andExpect(request().asyncStarted())
                .andExpect(header().string("X-Accel-Buffering", "no")).andReturn();
    }

    private void expectEvent(MvcResult stream, String field, String contents) {
        await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
            String frames = stream.getResponse().getContentAsString();
            assertTrue(frames.contains("event:seats"), frames);
            String last = frames.substring(frames.lastIndexOf("event:seats"));
            assertTrue(last.contains("\"" + field + "\":[" + contents + "]"), last);
            assertFalse(frames.contains(own.toString()));
            assertFalse(frames.contains("userId"));
            assertFalse(frames.contains("paymentReference"));
        });
    }

    @Test
    void streamReflectsCommittedChangesAndReconnectsFromCurrentState() throws Exception {
        UUID other = f.select(f.other);
        var events = subscribe();
        expectEvent(events, "held", "");
        f.service.updateSeat(other, f.seat(0), true);
        expectEvent(events, "held", "" + f.seat(0));
        f.service.updateSeat(other, f.seat(0), false);
        expectEvent(events, "held", "");
        f.service.updateSeat(own, f.seat(0), true);
        expectEvent(events, "mine", "" + f.seat(0));
        expectEvent(subscribe(), "mine", "" + f.seat(0));
        page("seat-snapshot", show).andExpect(status().isOk())
                .andExpect(jsonPath("$.mine[0]").value(f.seat(0))).andExpect(jsonPath("$.held").isEmpty());
    }

    @Test
    void paymentAndCleanupReachOtherCustomers() throws Exception {
        var events = subscribe();
        String ref = f.startPayment(f.other);
        expectEvent(events, "held", f.seat(0) + "," + f.seat(1));
        f.pay(ref, 240000);
        expectEvent(events, "sold", f.seat(0) + "," + f.seat(1));
        var next = f.select(f.other);
        f.service.updateSeat(next, f.seat(2), true);
        expectEvent(events, "held", "" + f.seat(2));
        f.expire(next);
        f.service.expireHold(next);
        expectEvent(events, "held", "");
    }

    @Test
    void snapshotsRejectOtherAccountsAndDifferentOrExpiredShowtimes() throws Exception {
        page("seat-events", f.laterShowtime.getShowtimeId()).andExpect(status().isGone());
        viewer.setAttribute("UserID", f.other.getUserId());
        page("seat-snapshot", show).andExpect(status().isGone());
        viewer.setAttribute("UserID", f.customer.getUserId());
        f.expire(own);
        page("seat-events", show).andExpect(status().isGone());
    }

    @Test
    void threeStreamsPerSessionAndLogoutReleasesThem() throws Exception {
        subscribe();
        subscribe();
        subscribe();
        page("seat-events", show).andExpect(status().isTooManyRequests());
        viewer.invalidate();
    }

    @Test
    void rollbackDoesNotNotifyAndSwitchingShowtimeDropsTheOldStream() throws Exception {
        var events = subscribe();
        expectEvent(events, "mine", "");
        var counter = meters.counter("cinema.seats.changes");
        double before = counter.count();
        f.tx.executeWithoutResult(tx -> {
            f.service.updateSeat(own, f.seat(1), true);
            tx.setRollbackOnly();
        });
        assertEquals(before, counter.count());
        page("seat-snapshot", show).andExpect(jsonPath("$.mine").isEmpty());
        f.select(f.customer, own, f.laterShowtime);
        page("seat-snapshot", show).andExpect(status().isGone());
        assertEquals(0, meters.get("cinema.seats.connections").gauge().value());
    }

    @Test
    void seatWritesRejectAnOldTabAndAChangedAccount() throws Exception {
        assertFalse(f.service.updateSeat(own, f.seat(0), true, f.customer.getUserId(),
                f.laterShowtime.getShowtimeId()).selected());
        assertFalse(f.service.updateSeat(own, f.seat(0), true, f.other.getUserId(), show).selected());
        page("seat-snapshot", show).andExpect(jsonPath("$.mine").isEmpty());
    }

    @Test
    void unavailableRedisDoesNotPreventLocalUpdates() throws Exception {
        var redis = mock(StringRedisTemplate.class);
        when(redis.getRequiredConnectionFactory()).thenReturn(mock(RedisConnectionFactory.class));
        when(redis.convertAndSend("offline:seats", String.valueOf(show)))
                .thenThrow(new RedisConnectionFailureException("Test outage"));
        var sender = new SeatNotifications(redis, context.getBean(SeatStreams.class), meters, "offline:");
        try {
            var events = subscribe();
            expectEvent(events, "mine", "");
            double before = meters.counter("cinema.seats.redis.errors").count();
            sender.publish(new SeatsChanged(show, null));
            await().atMost(Duration.ofSeconds(4)).until(() -> meters.counter("cinema.seats.redis.errors").count() > before);
            f.service.updateSeat(own, f.seat(0), true);
            expectEvent(events, "mine", "" + f.seat(0));
        } finally {
            sender.stop();
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "REDIS_TEST_PORT", matches = "[0-9]+")
    void redisNotifiesAnotherInstanceOfTheScreening() throws Exception {
        var connection = new LettuceConnectionFactory("127.0.0.1", Integer.parseInt(System.getenv("REDIS_TEST_PORT")));
        connection.afterPropertiesSet();
        var redis = new StringRedisTemplate(connection);
        var otherNode = mock(SeatStreams.class);
        String prefix = "live-test:" + UUID.randomUUID() + ":";
        var listener = new SeatNotifications(redis, otherNode, meters, prefix);
        var sender = new SeatNotifications(redis, mock(SeatStreams.class), meters, prefix);
        try {
            listener.subscribe();
            await().atMost(Duration.ofSeconds(5)).until(() -> redis.convertAndSend(prefix + "seats", "0") > 0);
            sender.publish(new SeatsChanged(show, own));
            verify(otherNode, timeout(4000)).invalidate(show);
        } finally {
            sender.stop();
            listener.stop();
            connection.destroy();
        }
    }
}
