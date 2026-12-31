package com.cinema.management.service.email;

import com.cinema.management.model.entity.account.User;
import com.cinema.management.model.entity.booking.Combo;
import com.cinema.management.model.entity.movie.Movie;
import com.cinema.management.model.entity.theater.Room;
import com.cinema.management.service.booking.BookingFixture;
import com.cinema.management.service.booking.BookingService.Status;
import com.cinema.management.util.Vietnam;
import org.junit.jupiter.api.*;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mail.MailSendException;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** A paid order is emailed once with everything the customer needs, and never at the expense of the payment. */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:ticket_email;MODE=MSSQLServer;DB_CLOSE_DELAY=-1",
        "cinema.public-base-url=https://cinema.example/", "cinema.booking.ticket-email.retry-after=20ms"
})
class TicketEmailIntegrationTests {
    @Autowired private WebApplicationContext context;
    @MockitoBean private EmailSender emails;
    private BookingFixture f;

    @BeforeEach
    void setUp() {
        f = new BookingFixture(context);
        when(emails.sendHtmlEmail(any(), any(), any())).thenReturn(CompletableFuture.completedFuture(null));
    }

    @AfterEach
    void cleanUp() { f.deleteAll(); }

    @Test
    void aPaidOrderIsEmailedWithAllItsDetails() {
        assertEquals(Status.SUCCESS, f.pay(f.startPayment(f.customer), 240_000).status());

        var subject = ArgumentCaptor.forClass(String.class);
        var html = ArgumentCaptor.forClass(String.class);
        verify(emails, timeout(5000)).sendHtmlEmail(eq(f.customer.getEmail()), subject.capture(), html.capture());
        assertTrue(subject.getValue().startsWith("Vé xem phim Phim A, 18:00 ngày "), subject.getValue());
        for (String expected : List.of("cid:cosmos-logo", "Thanh toán thành công", "Xin chào " + f.customer.getFullName(),
                "Phim A", Vietnam.date(f.showtime.getDate()), "18:00", "IMAX 3", "A1, A2", "2 vé xem phim", "180.000 ₫",
                "2 × Combo bắp nước", "60.000 ₫", "240.000 ₫", "href=\"https://cinema.example/account/profile\"")) {
            assertTrue(html.getValue().contains(expected), expected);
        }
        List<String> codes = f.tx.execute(status ->
                f.em.createQuery("select t.ticketCode from Ticket t", String.class).getResultList());
        assertEquals(2, codes.size());
        codes.forEach(code -> assertTrue(html.getValue().contains(code)));
    }

    @Test
    void theSameNotificationTwiceSendsOneEmailAndAWrongAmountNone() {
        String reference = f.startPayment(f.customer);
        f.pay(reference, 1_000);
        verify(emails, after(300).never()).sendHtmlEmail(any(), any(), any());

        f.pay(reference, 240_000);
        f.pay(reference, 240_000);
        verify(emails, after(500).times(1)).sendHtmlEmail(any(), any(), any());
    }

    @Test
    void aSlowMailServerDoesNotDelayThePayment() throws Exception {
        var release = new CountDownLatch(1);
        when(emails.sendHtmlEmail(any(), any(), any())).thenAnswer(call -> {
            release.await(10, TimeUnit.SECONDS);
            return CompletableFuture.completedFuture(null);
        });
        String reference = f.startPayment(f.customer);
        try {
            assertEquals(Status.SUCCESS, assertTimeoutPreemptively(java.time.Duration.ofSeconds(5),
                    () -> f.pay(reference, 240_000)).status());
            assertEquals("Success", f.one("select p.status from PaymentIntent p", String.class));
        } finally {
            release.countDown();
        }
        verify(emails, timeout(5000)).sendHtmlEmail(any(), any(), any());
    }

    @Test
    void aFailedEmailIsTriedAgainAndTheOrderStaysPaid() {
        when(emails.sendHtmlEmail(any(), any(), any()))
                .thenThrow(new MailSendException("refused"))
                .thenReturn(CompletableFuture.failedFuture(new IllegalStateException("not configured")))
                .thenReturn(CompletableFuture.completedFuture(null));
        assertEquals(Status.SUCCESS, f.pay(f.startPayment(f.customer), 240_000).status());
        verify(emails, after(700).times(3)).sendHtmlEmail(any(), any(), any());
        assertEquals("Success", f.one("select p.status from PaymentIntent p", String.class));
    }

    @Test
    void givesUpAfterThreeAttempts() {
        when(emails.sendHtmlEmail(any(), any(), any())).thenThrow(new MailSendException("refused"));
        f.pay(f.startPayment(f.customer), 240_000);
        verify(emails, after(700).times(3)).sendHtmlEmail(any(), any(), any());
    }

    @Test
    void namesFromTheDatabaseCannotAddHtml() {
        f.tx.executeWithoutResult(status -> {
            f.em.find(Movie.class, f.movie.getMovieId()).setTitle("<b>Phim</b>\r\nBcc: x");
            f.em.find(User.class, f.customer.getUserId()).setFullName("<img src=x> 100%s");
            f.em.find(Combo.class, f.combo.getComboId()).setComboName("<i>Combo</i>");
            f.em.createQuery("select r from Room r", Room.class).getSingleResult().setRoomName("<u>1</u>");
        });
        f.pay(f.startPayment(f.customer), 240_000);
        var subject = ArgumentCaptor.forClass(String.class);
        var html = ArgumentCaptor.forClass(String.class);
        verify(emails, timeout(5000)).sendHtmlEmail(any(), subject.capture(), html.capture());
        assertFalse(subject.getValue().matches("(?s).*[\r\n].*"));
        for (String tag : List.of("<b>", "<img src=x>", "<i>", "<u>")) assertFalse(html.getValue().contains(tag), tag);
        assertTrue(html.getValue().contains("&lt;img src=x&gt; 100%s"));
    }

    @Test
    void thePagesBeforeAndAfterThePaymentShowTheWholeOrder() throws Exception {
        MockMvc mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        List<String> order = List.of("Phim A", Vietnam.date(f.showtime.getDate()), "18:00", "IMAX 3", ">IMAX<", ">A1<",
                ">A2<", "2 × Combo bắp nước", "240.000 ₫", f.customer.getEmail());
        String reference = f.startPayment(f.customer);
        String before = page(mvc, "/booking/payment", reference);
        order.forEach(expected -> assertTrue(before.contains(expected), "Payment page: " + expected));

        f.pay(reference, 240_000);
        Integer booking = f.one("select b.bookingId from Booking b", Integer.class);
        String after = page(mvc, "/booking/payment-success?bookingId=" + booking, reference);
        order.forEach(expected -> assertTrue(after.contains(expected), "Success page: " + expected));
        assertTrue(after.contains("Đã thanh toán"));
    }

    private String page(MockMvc mvc, String path, String reference) throws Exception {
        var session = BookingFixture.session(f.customer);
        session.setAttribute("PaymentReference", reference);
        return mvc.perform(get(path).session(session).with(user(f.customer.getEmail()).roles("KhachHang")))
                .andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
    }
}
