package com.cinema.management.service.payment;

import com.cinema.management.model.entity.account.User;
import com.cinema.management.service.booking.BookingFixture;
import com.cinema.management.service.booking.BookingService.Status;
import com.cinema.management.repository.payment.UnmatchedPaymentRepository;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.InvalidDataAccessResourceUsageException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** The table is created by hand; a database without it must not stop customers from paying. */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:missing_table;MODE=MSSQLServer;DB_CLOSE_DELAY=-1")
@DirtiesContext
class MissingUnmatchedPaymentTableTests {
    @Autowired private WebApplicationContext context;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private UnmatchedPaymentRepository payments;
    @Autowired private org.springframework.transaction.PlatformTransactionManager transactions;
    @Autowired private UnmatchedPaymentTable table;

    @Test
    void theTableIsFoundAtStart() { assertTrue(table.isPresent()); }

    @Test
    void customersPayWithoutTheTableAndItIsNoticedOnceCreated() throws Exception {
        var f = new BookingFixture(context);
        MockMvc mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        jdbc.execute("ALTER TABLE unmatched_payments RENAME TO not_yet_created");
        var missing = new UnmatchedPaymentTable(payments, transactions);
        missing.check();
        assertFalse(missing.isPresent());
        // The running application starts in the same state.
        org.springframework.test.util.ReflectionTestUtils.setField(table, "confirmed", false);
        table.check();
        assertFalse(table.isPresent());

        String reference = f.startPayment(f.customer);
        MockHttpSession session = BookingFixture.session(f.customer);
        session.setAttribute("PaymentReference", reference);
        mvc.perform(as(f.customer, session, get("/booking/payment"))).andExpect(status().isOk())
                .andExpect(content().string(containsString(reference)));
        mvc.perform(as(f.customer, session, get("/booking/payment-status").param("paymentReference", reference)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("Pending"));
        mvc.perform(as(f.customer, session, get("/booking/pending-payment"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.underReview").value(false));
        mvc.perform(as(f.customer, session, post("/booking/resume-payment").param("paymentReference", reference).with(csrf())))
                .andExpect(redirectedUrl("/booking/payment"));

        // Not acknowledged, so SePay sends the notification again until the money can be recorded.
        assertThrows(InvalidDataAccessResourceUsageException.class, () -> f.pay(reference, 1_000));
        assertEquals(Status.SUCCESS, f.pay(reference, 240_000).status());
        mvc.perform(as(f.customer, session, get("/booking/payment-status").param("paymentReference", reference)))
                .andExpect(jsonPath("$.status").value("Success"));

        String second = f.startPayment(f.other, 2);
        assertEquals(Status.SUCCESS, f.service.cancelPayment(f.other.getUserId(), second).status());

        jdbc.execute("ALTER TABLE not_yet_created RENAME TO unmatched_payments");
        table.check();
        assertTrue(table.isPresent());
        f.deleteAll();
        var next = new BookingFixture(context);
        String third = next.startPayment(next.customer);
        next.pay(third, 1_000);
        assertEquals(Status.PROCESSING, next.service.getPaymentPage(next.customer.getUserId(), third).status());
        next.deleteAll();
    }

    private static MockHttpServletRequestBuilder as(User user, MockHttpSession session, MockHttpServletRequestBuilder request) {
        return request.session(session).with(user(user.getEmail()).roles("KhachHang"));
    }
}
