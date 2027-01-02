package com.cinema.management.service.announcement;

import com.cinema.management.model.dto.request.AnnouncementRequest;
import com.cinema.management.model.entity.account.User;
import com.cinema.management.model.entity.announcement.*;
import com.cinema.management.model.entity.announcement.Announcement.*;
import com.cinema.management.model.entity.booking.Booking;
import com.cinema.management.repository.announcement.*;
import com.cinema.management.service.announcement.AnnouncementService.InvalidAnnouncement;
import com.cinema.management.service.email.EmailSender;
import com.cinema.management.util.Vietnam;
import jakarta.mail.MessagingException;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.*;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;

import java.net.ConnectException;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;

import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.*;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:announcements;MODE=MSSQLServer;DB_CLOSE_DELAY=-1",
        "cinema.public-base-url=https://cinema.example", "cinema.contact.phone=0900 000 000",
        "cinema.announcements.emails-per-minute=4", "cinema.announcements.emails-per-day=6",
        "security.jwt.key=12345678901234567890123456789012", "spring.jpa.properties.hibernate.generate_statistics=true"
})
@DirtiesContext
class AnnouncementIntegrationTests {
    private record Sent(String to, String subject, String html, Map<String, String> headers) { }

    @Autowired private WebApplicationContext context;
    @Autowired private AnnouncementService service;
    @Autowired private AnnouncementMailer mailer;
    @Autowired private AnnouncementBoard board;
    @Autowired private AnnouncementTables tables;
    @Autowired private MarketingConsentService consents;
    @Autowired private EntityManager em;
    @Autowired private PlatformTransactionManager transactions;
    @Autowired private JdbcTemplate jdbc;
    @MockitoBean private EmailSender emails;
    private final List<Sent> sent = new CopyOnWriteArrayList<>();
    private TransactionTemplate tx;
    private MockMvc mvc;
    private User admin;

    @BeforeEach
    void setUp() {
        tx = new TransactionTemplate(transactions);
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        when(emails.sendHtmlEmail(anyString(), anyString(), anyString(), any())).thenAnswer(call -> {
            sent.add(new Sent(call.getArgument(0), call.getArgument(1), call.getArgument(2), call.getArgument(3)));
            return CompletableFuture.completedFuture(null);
        });
        when(emails.sendHtmlEmail(anyString(), anyString(), anyString())).thenAnswer(call -> {
            sent.add(new Sent(call.getArgument(0), call.getArgument(1), call.getArgument(2), Map.of()));
            return CompletableFuture.completedFuture(null);
        });
        admin = account("admin", "Admin", true, true);
        board.refresh();
        ReflectionTestUtils.setField(mailer, "pausedUntil", Instant.EPOCH);
    }

    @AfterEach
    void cleanUp() {
        tx.executeWithoutResult(status -> List.of("AnnouncementRecipient", "Announcement", "MarketingConsent", "Booking", "User")
                .forEach(entity -> em.createQuery("delete from " + entity).executeUpdate()));
    }

    @Test
    void advertisingReachesAllCustomersWhoHaveNotRefusedAndEachOfThemOnce() {
        User silent = customer("silent"), agreed = customer("agreed"), refused = customer("refused"), changed = customer("changed");
        account("blocked", "KhachHang", false, true);
        User unconfirmed = account("unconfirmed", "KhachHang", true, false);
        account("staff", "Staff", true, true);
        for (User user : List.of(agreed, changed)) consents.change(user.getUserId(), true);
        assertTrue(consents.change(refused.getUserId(), false), "Also possible without having agreed before");
        assertTrue(consents.change(changed.getUserId(), false));
        assertFalse(consents.change(changed.getUserId(), false));
        assertTrue(consents.receives(silent.getUserId()) && consents.receives(agreed.getUserId()));
        assertFalse(consents.receives(refused.getUserId()) || consents.receives(changed.getUserId()));
        awaitSent(2); // The confirmations.
        sent.clear();

        int id = publish(form(Kind.EVENT));
        for (int i = 0; i < 3; i++) mailer.run();

        assertEquals(List.of(silent.getEmail(), agreed.getEmail(), unconfirmed.getEmail()), sent.stream().map(Sent::to).toList());
        Sent email = sent.get(1);
        assertEquals("[QC] Đêm phim gia đình", email.subject());
        String link = "https://cinema.example/email/unsubscribe?token=" + consents.token(agreed.getUserId());
        for (String expected : List.of("cid:cosmos-logo", "Xin chào Khách agreed", "Đoạn một<br>dòng hai", "Đoạn hai",
                "href=\"https://cinema.example/booking\"", "Xem lịch chiếu", "src=\"https://img.example/a.jpg\"",
                "vì có tài khoản tại COSMOS Cinema", "quyền từ chối tất cả", "href=\"" + link + "\"", "trả lời email này", "0900 000 000")) {
            assertTrue(email.html().contains(expected), expected);
        }
        assertEquals("<" + link + ">", email.headers().get("List-Unsubscribe"));
        assertEquals("List-Unsubscribe=One-Click", email.headers().get("List-Unsubscribe-Post"));
        var item = service.history().getFirst();
        assertEquals(List.of(id, 3L, 3L, 0L), List.of(item.id(), item.total(), item.sent(), item.failed()));
        assertEquals(Status.DONE, item.status());
    }

    @Test
    void serviceMessagesReachAllCustomersWithoutALabelAndCanBeLimitedToChosenOnes() {
        User one = customer("one"), other = customer("other"), refused = customer("refused");
        consents.change(refused.getUserId(), false);
        awaitSent(1);
        sent.clear();
        publish(form(Kind.SERVICE));
        mailer.run();
        assertEquals(3, sent.size());
        assertEquals("Đêm phim gia đình", sent.getFirst().subject());
        assertTrue(sent.getFirst().headers().isEmpty());
        assertFalse(sent.getFirst().html().contains("unsubscribe"));

        sent.clear();
        AnnouncementRequest chosen = chosen(Kind.EVENT, one, refused, admin);
        chosen.setRecipientIds(chosen.getRecipientIds() + ",999999," + one.getUserId());
        int id = publish(chosen);
        assertEquals(0, sent.size());
        mailer.run();
        assertEquals(List.of(one.getEmail()), sent.stream().map(Sent::to).toList(), "Chosen, a customer and not refused");
        assertEquals(List.of(2L, 1L, 1L), List.of(counts().total(), counts().sent(), counts().skipped()));

        AnnouncementRequest again = service.load(id).orElseThrow();
        assertNull(again.getId());
        assertEquals(Audience.SELECTED, again.getAudience());
        assertEquals(Set.of(one.getUserId(), refused.getUserId()), numbers(again));
        assertFalse(numbers(again).contains(other.getUserId()));
    }

    @Test
    void aDraftRemembersTheChosenAccountsAndSendsNothingUntilItIsSent() {
        User one = customer("one"), two = customer("two"), three = customer("three");
        int id = service.save(chosen(Kind.EVENT, one, two), admin.getUserId());
        mailer.run();
        assertEquals(0, sent.size());
        AnnouncementRequest draft = service.load(id).orElseThrow();
        assertEquals(Set.of(one.getUserId(), two.getUserId()), numbers(draft));

        draft.setRecipientIds(two.getUserId() + ", " + three.getUserId());
        assertEquals(id, service.save(draft, admin.getUserId()));
        assertEquals(2, service.review(id).orElseThrow().recipients());
        draft.setAudience(Audience.ALL);
        service.save(draft, admin.getUserId());
        assertEquals(3, service.review(id).orElseThrow().recipients());
        draft.setAudience(Audience.SELECTED); draft.setRecipientIds("");
        service.save(draft, admin.getUserId());
        assertThrows(InvalidAnnouncement.class, () -> service.send(id));
        assertThrows(InvalidAnnouncement.class, () -> service.requireRecipients(draft));
        draft.setRecipientIds("1;drop");
        assertThrows(InvalidAnnouncement.class, () -> service.save(draft, admin.getUserId()));
        draft.setRecipientIds(String.join(",", java.util.stream.IntStream.rangeClosed(100_000, 103_000).mapToObj(String::valueOf).toList()) + "," + three.getUserId());
        service.save(draft, admin.getUserId());
        service.send(id);
        mailer.run();
        assertEquals(List.of(three.getEmail()), sent.stream().map(Sent::to).toList());
    }

    @Test
    void theListShowsEveryCustomerAndNobodyElse() throws Exception {
        User buyer = customer("buyer"), refused = customer("refused");
        account("new", "KhachHang", true, false);
        account("staff", "Staff", true, true);
        account("blocked", "KhachHang", false, true);
        consents.refuseAtRegistration(refused.getEmail());
        tx.executeWithoutResult(status -> {
            var booking = new Booking(); booking.setUser(em.getReference(User.class, buyer.getUserId()));
            booking.setBookingDate(LocalDateTime.now()); booking.setStatus("Confirmed"); em.persist(booking);
            em.find(User.class, buyer.getUserId()).setExternalProvider("Google");
        });
        String mine = "$[?(@.email == '%s')]";
        mvc.perform(asAdmin(session(admin), get("/admin/announcements/customers"))).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store")).andExpect(jsonPath("$.length()").value(4))
                .andExpect(jsonPath(mine + ".buyer", buyer.getEmail()).value(true))
                .andExpect(jsonPath(mine + ".refused", buyer.getEmail()).value(false))
                .andExpect(jsonPath(mine + ".google", buyer.getEmail()).value(true))
                .andExpect(jsonPath(mine + ".google", refused.getEmail()).value(false))
                .andExpect(jsonPath(mine + ".refused", refused.getEmail()).value(true))
                .andExpect(jsonPath(mine + ".confirmed", "khach-new@example.com").value(false))
                .andExpect(jsonPath(mine + ".active", "khach-blocked@example.com").value(false))
                .andExpect(content().string(not(anyOf(containsString("khach-staff"), containsString(admin.getEmail())))))
                .andExpect(content().string(not(containsStringIgnoringCase("password"))));
        mvc.perform(get("/admin/announcements/customers").with(user("staff").roles("Staff"))).andExpect(status().isForbidden());
        mvc.perform(get("/admin/announcements/customers").with(user("c").roles("KhachHang"))).andExpect(status().isForbidden());
    }

    @Test
    void sendsSlowlyAndStopsAtTheDailyNumber() {
        for (int i = 0; i < 9; i++) customer("c" + i);
        publish(form(Kind.SERVICE));
        mailer.run();
        assertEquals(4, sent.size());
        mailer.run();
        assertEquals(6, sent.size());
        mailer.run();
        assertEquals(6, sent.size(), "The rest waits for the next day");
        assertEquals(Status.SENDING, service.history().getFirst().status());
        tx.executeWithoutResult(status -> em.createQuery("update AnnouncementRecipient r set r.updatedAtUtc = :t where r.status = 'SENT'")
                .setParameter("t", Instant.now().minus(Duration.ofHours(25))).executeUpdate());
        mailer.run();
        assertEquals(9, sent.size());
        assertEquals(9, sent.stream().map(Sent::to).distinct().count());
        assertEquals(Status.DONE, service.history().getFirst().status());
    }

    @Test
    void stoppingAndRefusingTakeEffectForEmailsThatHaveNotLeft() {
        List<User> customers = new ArrayList<>();
        for (int i = 0; i < 6; i++) customers.add(customer("c" + i));
        int id = publish(form(Kind.EVENT));
        mailer.run();
        assertEquals(4, sent.size());
        consents.change(customers.get(4).getUserId(), false);
        awaitSent(5);
        assertEquals("Đã ngừng gửi email quảng cáo", sent.get(4).subject());
        mailer.run();
        assertEquals(6, sent.size());
        assertEquals(customers.get(5).getEmail(), sent.get(5).to());
        assertEquals(1, service.history().getFirst().skipped());

        int second = publish(form(Kind.SERVICE));
        assertTrue(service.stop(second));
        assertFalse(service.stop(second));
        mailer.run();
        assertEquals(6, sent.size());
        assertFalse(service.stop(id), "It had finished before");
        assertThrows(InvalidAnnouncement.class, () -> service.send(second));
    }

    @Test
    void anUnreachableMailServerLosesNobodyAndASingleBadAddressDoesNotStopTheOthers() {
        for (int i = 0; i < 3; i++) customer("c" + i);
        publish(form(Kind.SERVICE));
        fail(new MailSendException("connection failed", new MessagingException("x", new ConnectException("refused"))));
        mailer.run();
        assertEquals(0, counts().failed());

        fail(new MailSendException(Map.of("message", new MessagingException("550 5.4.5 Daily user sending limit exceeded"))));
        mailer.run();
        assertEquals(0, counts().failed(), "Kept for later");
        mailer.run();
        verify(emails, times(2)).sendHtmlEmail(anyString(), anyString(), anyString(), any());
        ReflectionTestUtils.setField(mailer, "pausedUntil", Instant.EPOCH);

        fail(new MailSendException(Map.of("message", new MessagingException("550 5.1.1 No such user"))));
        mailer.run();
        assertEquals(List.of(3L, 2L, 1L), List.of(counts().total(), counts().sent(), counts().failed()));
        assertEquals(Status.DONE, counts().status());
    }

    @Test
    void anEmailInterruptedByARestartIsNotSentTwice() {
        customer("one");
        publish(form(Kind.SERVICE));
        when(emails.sendHtmlEmail(anyString(), anyString(), anyString(), any())).thenAnswer(call -> { throw new Error("killed"); });
        assertThrows(Error.class, mailer::run);
        reset(emails);
        mailer.run();
        verifyNoInteractions(emails);
        tx.executeWithoutResult(status -> em.createQuery("update AnnouncementRecipient r set r.updatedAtUtc = :t")
                .setParameter("t", Instant.now().minus(Duration.ofMinutes(11))).executeUpdate());
        mailer.run();
        verifyNoInteractions(emails);
        assertEquals(1, counts().failed());
        assertEquals(Status.DONE, counts().status());
    }

    @Test
    void theWebsiteShowsPublishedAnnouncementsUntilTheirLastDay() throws Exception {
        AnnouncementRequest later = form(Kind.EVENT); later.setByEmail(false); later.setTitle("Later");
        later.setSendAt(Vietnam.now().plusHours(2));
        int scheduled = service.save(later, admin.getUserId());
        service.send(scheduled);
        AnnouncementRequest web = form(Kind.EVENT); web.setByEmail(false); web.setTitle("<b>Now</b>"); web.setWebUntil(Vietnam.today());
        int id = publish(web);
        mailer.run();
        mvc.perform(get("/announcements")).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("max-age=60")))
                .andExpect(jsonPath("$.length()").value(1)).andExpect(jsonPath("$[0].id").value(id))
                .andExpect(jsonPath("$[0].title").value("<b>Now</b>")).andExpect(jsonPath("$[0].linkPath").value("/booking"));
        assertTrue(sent.isEmpty());

        tx.executeWithoutResult(status -> em.find(Announcement.class, id).setWebUntil(Vietnam.today().minusDays(1)));
        board.refresh();
        assertTrue(board.latest().isEmpty());
        tx.executeWithoutResult(status -> em.find(Announcement.class, id).setWebUntil(null));
        board.refresh();
        assertEquals(1, board.latest().size());
        service.hide(id);
        assertTrue(board.latest().isEmpty());
    }

    @Test
    void theAdminWritesReviewsAndSendsOnPages() throws Exception {
        customer("one");
        consents.refuseAtRegistration(customer("two").getEmail());
        account("three", "KhachHang", true, false);
        var session = session(admin);
        String page = mvc.perform(asAdmin(session, get("/admin/announcements"))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(page.contains("Xem lại và gửi") && page.contains("Chưa có thông báo nào"));

        mvc.perform(asAdmin(session, submit("review").param("audience", "SELECTED").param("recipientIds", ""))).andExpect(status().isOk())
                .andExpect(content().string(containsString("Chưa có người nhận email")));
        assertTrue(service.history().isEmpty());
        String location = mvc.perform(asAdmin(session, submit("review").param("audience", "ALL"))).andExpect(status().is3xxRedirection())
                .andReturn().getResponse().getRedirectedUrl();
        int id = service.history().getFirst().id();
        assertEquals("/admin/announcements?id=" + id + "&review=true", location);
        mvc.perform(asAdmin(session, get(location))).andExpect(status().isOk())
                .andExpect(content().string(allOf(containsString("Gửi cho 2 người"), containsString("Gửi tới 2 người"),
                        containsString("Trong đó có 1 khách chưa xác nhận email"), containsString("khách đã ngừng nhận email quảng cáo"))));
        mvc.perform(asAdmin(session, post("/admin/announcements/send").param("id", "" + id))).andExpect(status().is3xxRedirection());
        mvc.perform(asAdmin(session, post("/admin/announcements/send").param("id", "" + id)))
                .andExpect(flash().attribute("errorMessage", containsString("đã được gửi")));
        mailer.run();
        assertEquals(2, sent.size());
        mvc.perform(asAdmin(session, get("/admin/announcements").param("id", "" + id))).andExpect(status().isOk())
                .andExpect(content().string(allOf(containsString("2/2"), containsString("Dùng lại"), containsString("Đã xong"))));

        sent.clear();
        mvc.perform(asAdmin(session, submit("test"))).andExpect(status().isOk())
                .andExpect(content().string(containsString("Đã gửi thử tới " + admin.getEmail())));
        assertEquals(admin.getEmail(), sent.getFirst().to());
        assertEquals("[Gửi thử] [QC] Tiêu đề", sent.getFirst().subject());
        mvc.perform(asAdmin(session, post("/admin/announcements/withdraw").param("email", " KHACH-ONE@example.com ")))
                .andExpect(flash().attribute("successMessage", containsString("Đã ngừng gửi")));
        assertEquals(2L, (long) tx.execute(status -> em.createQuery("select count(c) from MarketingConsent c where c.withdrawnAtUtc is not null", Long.class).getSingleResult()));
    }

    @Test
    void previewsEscapeEverythingTheAdminWrites() throws Exception {
        String html = mvc.perform(asAdmin(session(admin), post("/admin/announcements/preview").param("title", "<script>t</script>")
                        .param("body", "<img src=x onerror=1>\r\n\r\n100%s").param("byEmail", "true").param("kind", "EVENT")
                        .param("imageUrl", "https://img.example/a.jpg?x=\"onload=1")))
                .andExpect(status().isUnprocessableEntity()).andReturn().getResponse().getContentAsString();
        assertEquals("", html);
        html = mvc.perform(asAdmin(session(admin), post("/admin/announcements/preview").param("title", "<script>t</script>")
                        .param("body", "<img src=x onerror=1>\r\n\r\n100%s").param("byEmail", "true").param("kind", "EVENT")))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertFalse(html.contains("<script") || html.contains("<img src=x"));
        assertTrue(html.contains("&lt;img src=x onerror=1&gt;") && html.contains("100%s") && html.contains("/images/common/cosmos.png"));
    }

    @Test
    void refusesIncompleteOrUnsafeAnnouncementsAndTooManyInOneDay() {
        refused(form -> form.setTitle(" "));
        refused(form -> form.setTitle("x".repeat(101)));
        refused(form -> form.setBody(""));
        refused(form -> form.setBody("x".repeat(4001)));
        refused(form -> form.setImageUrl("http://img.example/a.jpg"));
        refused(form -> form.setImageUrl("javascript:alert(1)"));
        refused(form -> form.setLink("https://evil.example"));
        refused(form -> form.setLink("999999"));
        refused(form -> { form.setOnWeb(false); form.setByEmail(false); });
        refused(form -> form.setWebUntil(Vietnam.today().minusDays(1)));
        customer("one");
        for (int i = 0; i < 20; i++) publish(form(Kind.EVENT));
        int tooMany = service.save(form(Kind.EVENT), admin.getUserId());
        assertThrows(InvalidAnnouncement.class, () -> service.send(tooMany));
        assertDoesNotThrow(() -> publish(form(Kind.SERVICE)));
        AnnouncementRequest later = form(Kind.EVENT); later.setSendAt(Vietnam.now().plusDays(2));
        assertDoesNotThrow(() -> publish(later));
    }

    @Test
    void theLinkInAnEmailWorksWithoutSigningInButOnlyAfterAConfirmation() throws Exception {
        User customer = customer("one");
        String token = consents.token(customer.getUserId());
        mvc.perform(get("/email/unsubscribe").param("token", token)).andExpect(status().isOk())
                .andExpect(content().string(containsString("Ngừng nhận tất cả")));
        assertTrue(consents.receives(customer.getUserId()), "Opening the link changes nothing");
        String forged = (customer.getUserId() + 1) + token.substring(token.indexOf('.'));
        for (String wrong : List.of(forged, "", "x", "1.", token + "A", ".")) {
            mvc.perform(post("/email/unsubscribe").param("token", wrong)).andExpect(status().isOk())
                    .andExpect(content().string(containsString("Liên kết không đúng")));
        }
        assertTrue(consents.receives(customer.getUserId()));
        for (int i = 0; i < 2; i++) {
            mvc.perform(post("/email/unsubscribe").param("token", token).param("List-Unsubscribe", "One-Click"))
                    .andExpect(status().isOk()).andExpect(content().string(containsString("Đã ngừng gửi")));
        }
        assertFalse(consents.receives(customer.getUserId()));
        awaitSent(1);
        Thread.sleep(200);
        assertEquals(1, sent.size(), "Confirmed exactly once");
        assertEquals(customer.getEmail(), sent.getFirst().to());
    }

    @Test
    void customersChangeTheirChoiceOnTheProfileAndOnlyTheAdminSeesTheAdminPages() throws Exception {
        User customer = customer("one");
        var session = session(customer);
        mvc.perform(as(customer, session, get("/account/profile"))).andExpect(content().string(containsString("Ngừng nhận")));
        for (boolean agrees : new boolean[]{false, true}) {
            mvc.perform(as(customer, session, post("/account/marketing-consent").with(csrf()).param("agree", "" + agrees)))
                    .andExpect(redirectedUrl("/account/profile"));
            assertEquals(agrees, consents.receives(customer.getUserId()));
            mvc.perform(as(customer, session, get("/account/profile")))
                    .andExpect(content().string(containsString(agrees ? "Ngừng nhận" : "Nhận lại")));
        }
        mvc.perform(as(customer, session, post("/account/marketing-consent").param("agree", "false"))).andExpect(status().isForbidden());
        mvc.perform(post("/account/marketing-consent").with(csrf()).param("agree", "true")).andExpect(redirectedUrl("/account/login"));
        for (String path : List.of("save", "preview", "send", "stop", "hide", "withdraw")) {
            mvc.perform(as(customer, session, post("/admin/announcements/" + path).with(csrf()))).andExpect(status().isForbidden());
        }
        mvc.perform(as(customer, session, get("/admin/announcements"))).andExpect(status().isForbidden());
        mvc.perform(get("/admin/announcements").with(user("staff").roles("Staff"))).andExpect(status().isForbidden());
    }

    @Test
    void registrationSaysThatEmailsWillComeAndLetsTheCustomerRefuse() throws Exception {
        String html = mvc.perform(get("/account/register")).andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        var box = java.util.regex.Pattern.compile("<input type=\"checkbox\"[^>]*marketingRefused[^>]*>").matcher(html);
        assertTrue(box.find());
        assertFalse(box.group().contains("checked"));
        assertTrue(html.contains("Nếu không chọn, COSMOS Cinema sẽ gửi"));
        for (boolean refuses : new boolean[]{true, false}) {
            String email = "new" + refuses + "@example.com";
            var request = post("/account/register").with(csrf()).param("fullName", "Khách Mới").param("phoneNumber", "0901234567")
                    .param("email", email).param("dateOfBirth", "2000-01-01").param("password", "Password!1").param("confirmPassword", "Password!1");
            mvc.perform(refuses ? request.param("marketingRefused", "true") : request).andExpect(status().is3xxRedirection());
            Integer id = tx.execute(status -> em.createQuery("select u.userId from User u where u.email = :e", Integer.class).setParameter("e", email).getSingleResult());
            assertEquals(!refuses, consents.receives(id));
        }
        assertTrue(sent.stream().noneMatch(email -> email.subject().contains("Đã ngừng gửi")), "Nothing to confirm yet");
    }

    @Test
    void theWebsiteWorksWhileTheTablesAreMissing() throws Exception {
        User customer = customer("one");
        jdbc.execute("ALTER TABLE marketing_consents RENAME TO not_yet_created");
        ReflectionTestUtils.setField(tables, "confirmed", false);
        tables.check();
        try {
            assertFalse(tables.isPresent());
            mvc.perform(get("/announcements")).andExpect(status().isOk()).andExpect(content().json("[]"));
            mvc.perform(as(customer, session(customer), get("/account/profile"))).andExpect(status().isOk())
                    .andExpect(content().string(not(containsString("marketing-consent"))));
            mvc.perform(asAdmin(session(admin), get("/admin/announcements"))).andExpect(status().isOk())
                    .andExpect(content().string(containsString("thiếu bảng")));
            assertDoesNotThrow(mailer::run);
            assertFalse(consents.change(customer.getUserId(), true));
        } finally {
            jdbc.execute("ALTER TABLE not_yet_created RENAME TO marketing_consents");
            tables.check();
        }
        assertTrue(tables.isPresent());
    }

    @Test
    void theReviewWarnsAboutPeopleWhoHaveThreeAdvertisingEmailsWithinADay() throws Exception {
        User often = customer("often"), rarely = customer("rarely");
        for (int i = 0; i < 3; i++) publish(i < 2 ? form(Kind.EVENT) : chosen(Kind.EVENT, often));
        publish(form(Kind.SERVICE));
        for (int i = 0; i < 2; i++) mailer.run();
        int next = service.save(form(Kind.EVENT), admin.getUserId());
        assertEquals(1, service.review(next).orElseThrow().saturated());
        mvc.perform(asAdmin(session(admin), get("/admin/announcements").param("id", "" + next).param("review", "true")))
                .andExpect(content().string(containsString("1 khách đã nhận đủ 3 email quảng cáo")));
        assertEquals(0, service.review(service.save(chosen(Kind.EVENT, rarely), admin.getUserId())).orElseThrow().saturated());
        assertEquals(0, service.review(service.save(form(Kind.SERVICE), admin.getUserId())).orElseThrow().saturated());
        AnnouncementRequest later = form(Kind.EVENT); later.setSendAt(Vietnam.now().plusDays(2));
        assertEquals(0, service.review(service.save(later, admin.getUserId())).orElseThrow().saturated());
        assertDoesNotThrow(() -> service.send(next), "Only a warning");
    }

    /** The live database is a long round trip away. */
    @Test
    void thePagesNeedFewQueries() throws Exception {
        User one = customer("one"), two = customer("two");
        publish(form(Kind.EVENT));
        mailer.run();
        int id = service.save(chosen(Kind.EVENT, one, two), admin.getUserId());
        var session = session(admin);
        // Tests keep no films; on the website they come from the cache.
        assertEquals(List.of(2L, 2L), queries(asAdmin(session, get("/admin/announcements"))), "The list with all numbers, the films");
        assertEquals(List.of(1L, 1L), queries(asAdmin(session, get("/admin/announcements/customers"))));
        assertEquals(List.of(3L, 1L), queries(asAdmin(session, get("/admin/announcements").param("id", "" + id).param("review", "true"))),
                "The draft with its recipients, those with three emails, the list");
        assertEquals(List.of(3L, 1L), queries(asAdmin(session, post("/admin/announcements/send").param("id", "" + id))),
                "The draft, the events of the day, the new status");
    }

    /** Statements and transactions; each of both is at least one round trip. */
    private List<Long> queries(MockHttpServletRequestBuilder request) throws Exception {
        var statistics = em.getEntityManagerFactory().unwrap(org.hibernate.SessionFactory.class).getStatistics();
        statistics.clear();
        mvc.perform(request).andExpect(status().is(lessThan(400)));
        return List.of(statistics.getPrepareStatementCount(), statistics.getTransactionCount());
    }

    private AnnouncementRequest form(Kind kind) {
        var form = new AnnouncementRequest();
        form.setKind(kind); form.setTitle("Đêm phim  gia đình"); form.setBody("Đoạn một\r\ndòng hai\r\n\r\nĐoạn hai");
        form.setImageUrl("https://img.example/a.jpg"); form.setLink("schedule"); form.setByEmail(true); form.setAudience(Audience.ALL);
        return form;
    }

    private AnnouncementRequest chosen(Kind kind, User... accounts) {
        AnnouncementRequest form = form(kind);
        form.setAudience(Audience.SELECTED);
        form.setRecipientIds(String.join(",", Arrays.stream(accounts).map(account -> "" + account.getUserId()).toList()));
        return form;
    }

    private static Set<Integer> numbers(AnnouncementRequest form) {
        return Arrays.stream(form.getRecipientIds().split(",")).map(Integer::valueOf).collect(java.util.stream.Collectors.toSet());
    }

    private int publish(AnnouncementRequest form) {
        int id = service.save(form, admin.getUserId());
        service.send(id);
        return id;
    }

    private void refused(java.util.function.Consumer<AnnouncementRequest> change) {
        AnnouncementRequest form = form(Kind.EVENT);
        change.accept(form);
        assertThrows(InvalidAnnouncement.class, () -> service.save(form, admin.getUserId()));
    }

    /** The next email fails in this way, the following ones are sent. */
    private void fail(RuntimeException reason) {
        when(emails.sendHtmlEmail(anyString(), anyString(), anyString(), any())).thenThrow(reason)
                .thenReturn(CompletableFuture.completedFuture(null));
    }

    private AnnouncementService.HistoryItem counts() { return service.history().getFirst(); }

    private void awaitSent(int count) {
        long end = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (sent.size() < count && System.nanoTime() < end) java.util.concurrent.locks.LockSupport.parkNanos(10_000_000);
        assertEquals(count, sent.size());
    }

    private MockHttpServletRequestBuilder submit(String action) {
        return post("/admin/announcements/save").param("action", action).param("kind", "EVENT").param("title", "Tiêu đề")
                .param("body", "Nội dung").param("byEmail", "true").param("onWeb", "true").param("sendAt", "").param("webUntil", "");
    }

    private MockHttpServletRequestBuilder asAdmin(MockHttpSession session, MockHttpServletRequestBuilder request) {
        return request.session(session).with(user(admin.getEmail()).roles("Admin")).with(csrf());
    }

    private static MockHttpServletRequestBuilder as(User user, MockHttpSession session, MockHttpServletRequestBuilder request) {
        return request.session(session).with(user(user.getEmail()).roles("KhachHang"));
    }

    private static MockHttpSession session(User user) {
        var session = new MockHttpSession();
        session.setAttribute("UserID", user.getUserId()); session.setAttribute("UserEmail", user.getEmail());
        session.setAttribute("UserFullName", user.getFullName()); session.setAttribute("UserRole", user.getRole());
        return session;
    }

    private User customer(String name) { return account(name, "KhachHang", true, true); }

    private User account(String name, String role, boolean active, boolean confirmed) {
        return tx.execute(status -> {
            var user = new User(); user.setFullName("Khách " + name); user.setEmail("khach-" + name + "@example.com");
            user.setRole(role); user.setStatus(active); user.setEmailConfirmed(confirmed); em.persist(user); return user;
        });
    }
}
