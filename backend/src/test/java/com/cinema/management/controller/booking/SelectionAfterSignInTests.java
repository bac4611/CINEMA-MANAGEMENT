package com.cinema.management.controller.booking;

import com.cinema.management.model.entity.account.User;
import com.cinema.management.model.entity.theater.Showtime;
import com.cinema.management.service.account.AccountService;
import com.cinema.management.service.authentication.GoogleAuthService;
import com.cinema.management.service.booking.BookingFixture;
import com.cinema.management.service.booking.BookingSession.PendingBookingSelection;
import com.cinema.management.util.Vietnam;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.*;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.time.*;
import java.util.List;
import java.util.UUID;

import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** What a visitor picked before signing in is still picked afterwards, and nothing is held for them until then. */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:selection_after_sign_in;MODE=MSSQLServer;DB_CLOSE_DELAY=-1")
class SelectionAfterSignInTests {
    @Autowired private WebApplicationContext context;
    @MockitoBean private AccountService accounts;
    @MockitoBean private GoogleAuthService google;
    private BookingFixture f;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        f = new BookingFixture(context);
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        when(accounts.authenticate(any(), eq(true))).thenAnswer(call ->
                "right".equals(call.<com.cinema.management.model.dto.request.LoginRequest>getArgument(0).getPassword())
                        ? new AccountService.LoginResult(AccountService.LoginStatus.SUCCESS, f.customer)
                        : new AccountService.LoginResult(AccountService.LoginStatus.INVALID_CREDENTIALS, null));
    }

    @AfterEach
    void cleanUp() { f.deleteAll(); }

    @Test
    void showtimeOnTheMoviePageLeadsThroughSignInToItsSeats() throws Exception {
        mvc.perform(get("/movies/details").param("id", "" + f.movie.getMovieId())).andExpect(content().string(
                containsString("movieId=" + f.movie.getMovieId() + "&amp;showtimeId=" + f.showtime.getShowtimeId())));
        var session = new MockHttpSession();
        String key = pick(session, f.showtime);
        assertEquals(0L, f.one("select count(h) from BookingHold h", Long.class), "Nothing is held before signing in");
        String before = session.getId();

        mvc.perform(get("/account/login").session(session).param("selection", key))
                .andExpect(content().string(containsString("name=\"selection\" value=\"" + key + "\"")));
        // A wrong password must not lose the selection.
        mvc.perform(login(session, "wrong", key)).andExpect(status().isOk())
                .andExpect(content().string(containsString("name=\"selection\" value=\"" + key + "\"")));
        signIn(session, key);
        assertNotEquals(before, session.getId(), "Signing in must still change the session id");
        follow(session, key).andExpect(redirectedUrl("/booking/select-seats"));

        assertEquals(f.showtime.getShowtimeId(), session.getAttribute("SelectedShowtimeId"));
        UUID hold = UUID.fromString((String) session.getAttribute("BookingHoldId"));
        assertTrue(f.hold(hold).getExpiresAtUtc().isAfter(Instant.now().plusSeconds(590)));
        // Used once.
        follow(session, key).andExpect(redirectedUrl("/booking")).andExpect(flash().attribute("alertError", containsString("hết hạn")));
    }

    @Test
    void schedulePostAndMovieOnlyLinksAreRememberedToo() throws Exception {
        var session = new MockHttpSession();
        String key = selection(mvc.perform(post("/booking/select-showtime-from-schedule").with(csrf()).session(session)
                .param("movieId", "" + f.movie.getMovieId()).param("showtimeId", "" + f.laterShowtime.getShowtimeId())));
        signIn(session, key);
        follow(session, key).andExpect(redirectedUrl("/booking/select-seats"));
        assertEquals(f.laterShowtime.getShowtimeId(), session.getAttribute("SelectedShowtimeId"));

        session = new MockHttpSession();
        key = selection(mvc.perform(get("/booking/select-showtime").session(session).param("movieId", "" + f.movie.getMovieId())));
        signIn(session, key);
        follow(session, key).andExpect(redirectedUrl("/booking/select-showtime?movieId=" + f.movie.getMovieId()));
    }

    @Test
    void googleSignInKeepsTheSelection() throws Exception {
        when(google.isEnabled()).thenReturn(true);
        when(google.authenticate(any())).thenReturn(new GoogleAuthService.AuthenticationResult(
                GoogleAuthService.Status.SUCCESS, f.customer, null));
        var session = new MockHttpSession();
        String key = pick(session, f.showtime);
        mvc.perform(post("/google-auth/login").with(csrf()).session(session).param("selection", key).param("returnUrl", ""))
                .andExpect(redirectedUrl("/oauth2/authorization/google"));
        mvc.perform(get("/google-auth/callback").session(session).with(oauth2Login()))
                .andExpect(redirectedUrl("/booking/continue?selection=" + key));
        follow(session, key).andExpect(redirectedUrl("/booking/select-seats"));
    }

    @Test
    void unsafeOrForbiddenReturnAddressesAreIgnored() throws Exception {
        when(google.isEnabled()).thenReturn(true);
        when(google.authenticate(any())).thenReturn(new GoogleAuthService.AuthenticationResult(
                GoogleAuthService.Status.SUCCESS, f.customer, null));
        for (String url : List.of("https://evil.example", "//evil.example", "/\\evil.example", "/\t/evil.example", "/admin", "/staff/halls")) {
            var session = new MockHttpSession();
            mvc.perform(post("/google-auth/login").with(csrf()).session(session).param("returnUrl", url));
            mvc.perform(get("/google-auth/callback").session(session).with(oauth2Login())).andExpect(redirectedUrl("/home"));
        }
        var session = new MockHttpSession();
        mvc.perform(login(session, "right", "https://evil.example")).andExpect(redirectedUrl("/home"));
        follow(session, "https://evil.example").andExpect(redirectedUrl("/booking"));
    }

    @Test
    void aShowtimeThatIsGoneFullStartedOrOfAnotherMovieLeadsBackToTheSchedule() throws Exception {
        var full = f.select(f.other);
        for (int seat = 0; seat < 4; seat++) f.service.updateSeat(full, f.seat(seat), true);
        assertRefused(f.movie.getMovieId(), f.showtime.getShowtimeId(), "hết ghế");
        Showtime started = f.showtime(f.movie, f.showtime.getRoom(), Vietnam.now().minusMinutes(5));
        assertRefused(f.movie.getMovieId(), started.getShowtimeId(), "đã bắt đầu");
        assertRefused(f.movie.getMovieId(), Integer.MAX_VALUE, "không tồn tại");
        assertRefused(f.otherMovie.getMovieId(), f.laterShowtime.getShowtimeId(), "không tồn tại");
        assertEquals(1L, f.one("select count(h) from BookingHold h", Long.class), "Only the hold of the other customer");
        mvc.perform(get("/booking").param("movieId", "" + f.movie.getMovieId())).andExpect(status().isOk());
    }

    @Test
    void anExpiredSelectionIsNotUsed() throws Exception {
        var session = new MockHttpSession();
        String key = pick(session, f.showtime);
        var old = ((List<?>) session.getAttribute("PendingBookingSelections")).stream().map(PendingBookingSelection.class::cast)
                .map(item -> new PendingBookingSelection(item.key(), item.movieId(), item.showtimeId(), Instant.now().minusSeconds(1801)))
                .toList();
        session.setAttribute("PendingBookingSelections", old);
        signIn(session, key);
        follow(session, key).andExpect(redirectedUrl("/booking")).andExpect(flash().attributeExists("alertError"));
        assertEquals(0L, f.one("select count(h) from BookingHold h", Long.class));
    }

    @Test
    void anUnpaidOrderComesBeforeTheNewSelection() throws Exception {
        String reference = f.startPayment(f.customer);
        var session = new MockHttpSession();
        String key = pick(session, f.laterShowtime);
        signIn(session, key);
        follow(session, key).andExpect(redirectedUrl("/booking/payment"));
        assertEquals(reference, session.getAttribute("PaymentReference"));
        assertEquals(1L, f.one("select count(h) from BookingHold h", Long.class));
    }

    @Test
    void everyTabKeepsItsOwnShowtime() throws Exception {
        var session = new MockHttpSession();
        String first = pick(session, f.showtime);
        pick(session, f.laterShowtime);
        signIn(session, first);
        follow(session, first).andExpect(redirectedUrl("/booking/select-seats"));
        assertEquals(f.showtime.getShowtimeId(), session.getAttribute("SelectedShowtimeId"));
        for (int i = 0; i < 20; i++) pick(session = new MockHttpSession(), f.showtime);
        var many = new MockHttpSession();
        for (int i = 0; i < 20; i++) pick(many, f.showtime);
        assertEquals(5, ((List<?>) many.getAttribute("PendingBookingSelections")).size());
    }

    @Test
    void staffStillGoToTheirDashboardAndTheSelectionIsDropped() throws Exception {
        User staff = f.user("Staff");
        when(accounts.authenticate(any(), eq(true))).thenReturn(new AccountService.LoginResult(AccountService.LoginStatus.SUCCESS, staff));
        var session = new MockHttpSession();
        String key = pick(session, f.showtime);
        mvc.perform(login(session, "right", key)).andExpect(redirectedUrl("/staff"));
        assertNull(session.getAttribute("PendingBookingSelections"));
    }

    @Test
    void signingInAsSomeoneElseDoesNotTakeOverTheSeatsOfTheFirstAccount() throws Exception {
        UUID hold = f.select(f.other);
        var session = BookingFixture.session(f.other);
        session.setAttribute("BookingHoldId", hold.toString());
        signIn(session, "");
        assertNull(session.getAttribute("BookingHoldId"));
        assertEquals("Pending", f.hold(hold).getStatus());
    }

    private void assertRefused(int movieId, int showtimeId, String message) throws Exception {
        var session = new MockHttpSession();
        String key = selection(mvc.perform(get("/booking/select-showtime").session(session)
                .param("movieId", "" + movieId).param("showtimeId", "" + showtimeId)));
        signIn(session, key);
        follow(session, key).andExpect(redirectedUrl("/booking?movieId=" + movieId))
                .andExpect(flash().attribute("alertError", containsString(message)));
    }

    private String pick(MockHttpSession session, Showtime showtime) throws Exception {
        return selection(mvc.perform(get("/booking/select-showtime").session(session)
                .param("movieId", "" + f.movie.getMovieId()).param("showtimeId", "" + showtime.getShowtimeId())));
    }

    private static String selection(ResultActions result) throws Exception {
        String location = result.andExpect(status().is3xxRedirection()).andReturn().getResponse().getRedirectedUrl();
        assertTrue(location.startsWith("/account/login?selection="), location);
        return location.substring(location.indexOf('=') + 1);
    }

    private void signIn(MockHttpSession session, String key) throws Exception {
        mvc.perform(login(session, "right", key))
                .andExpect(redirectedUrl(key.isEmpty() ? "/home" : "/booking/continue?selection=" + key));
    }

    private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder login(
            MockHttpSession session, String password, String key) {
        return post("/account/login").with(csrf()).session(session).param("email", "a@example.com")
                .param("password", password).param("selection", key);
    }

    private ResultActions follow(MockHttpSession session, String key) throws Exception {
        return mvc.perform(get("/booking/continue").session(session).param("selection", key));
    }
}
