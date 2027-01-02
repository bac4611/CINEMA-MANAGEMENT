package com.cinema.management.controller.admin;

import com.cinema.management.model.dto.request.AnnouncementRequest;
import com.cinema.management.repository.announcement.AnnouncementRecipientRepository.Account;
import com.cinema.management.service.announcement.*;
import com.cinema.management.service.announcement.AnnouncementService.InvalidAnnouncement;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.*;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.nio.charset.StandardCharsets;
import java.util.List;

@Controller
@RequestMapping("/admin/announcements")
public class AnnouncementAdminController {
    private static final Logger log = LoggerFactory.getLogger(AnnouncementAdminController.class);
    private static final String PAGE = "redirect:/admin/announcements";
    private final AnnouncementService announcements;
    private final AnnouncementMailer mailer;
    private final MarketingConsentService consents;

    public AnnouncementAdminController(AnnouncementService announcements, AnnouncementMailer mailer,
                                       MarketingConsentService consents) {
        this.announcements = announcements;
        this.mailer = mailer;
        this.consents = consents;
    }

    @ModelAttribute
    public void disableCaching(HttpServletResponse response) { response.setHeader("Cache-Control", "no-store"); }

    @GetMapping
    public String page(@RequestParam(required = false) Integer id, @RequestParam(defaultValue = "false") boolean review,
                       Model model) {
        if (!announcements.isAvailable()) return show(model);
        var view = announcements.view(id, review);
        if (view.form() != null) model.addAttribute("form", view.form());
        if (view.review() != null) model.addAttribute("review", view.review());
        return show(model, view.history());
    }

    /** Only asked for when the admin wants to send emails. */
    @GetMapping("/customers")
    @ResponseBody
    public List<Account> customers() { return announcements.customers(); }

    @PostMapping("/save")
    public String save(@ModelAttribute("form") AnnouncementRequest form, BindingResult errors, @RequestParam String action,
                       HttpServletRequest request, Model model, RedirectAttributes flash) {
        if (errors.hasErrors()) return refuse(model, "Có ô chưa đúng định dạng. Vui lòng kiểm tra lại.");
        try {
            if (action.equals("test")) {
                String email = attribute(request, "UserEmail");
                announcements.sendTest(form, name(request), email);
                model.addAttribute("successMessage", "Đã gửi thử tới " + email + ". Thông báo chưa được lưu.");
                return show(model);
            }
            if (action.equals("review")) announcements.requireRecipients(form);
            int id = announcements.save(form, (Integer) request.getSession().getAttribute("UserID"));
            flash.addAttribute("id", id);
            if (action.equals("review")) flash.addAttribute("review", true);
            else flash.addFlashAttribute("successMessage", "Đã lưu nháp.");
            return PAGE;
        } catch (InvalidAnnouncement invalid) {
            return refuse(model, invalid.getMessage());
        } catch (RuntimeException failed) {
            if (!action.equals("test")) throw failed;
            log.warn("Test announcement could not be sent ({})", failed.getClass().getSimpleName());
            return refuse(model, "Chưa gửi thử được. Vui lòng kiểm tra cấu hình email rồi thử lại.");
        }
    }

    /** The email while it is being written. The page shows it in a frame without scripts. */
    @PostMapping("/preview")
    @ResponseBody
    public ResponseEntity<String> preview(@ModelAttribute AnnouncementRequest form, BindingResult errors, HttpServletRequest request) {
        var response = ResponseEntity.ok().contentType(new MediaType("text", "html", StandardCharsets.UTF_8));
        try {
            return errors.hasErrors() ? ResponseEntity.unprocessableEntity().build()
                    : response.body(announcements.preview(form, name(request)).preview());
        } catch (InvalidAnnouncement incomplete) {
            return ResponseEntity.unprocessableEntity().build();
        }
    }

    @PostMapping("/send")
    public String send(@RequestParam int id, RedirectAttributes flash) {
        try {
            announcements.send(id);
            mailer.wakeUp();
            flash.addFlashAttribute("successMessage", "Đã nhận thông báo. Email được gửi dần, bạn xem tiến độ ở mục Đã gửi.");
        } catch (InvalidAnnouncement invalid) {
            flash.addFlashAttribute("errorMessage", invalid.getMessage());
            flash.addAttribute("id", id);
        }
        return PAGE;
    }

    @PostMapping("/stop")
    public String stop(@RequestParam int id, RedirectAttributes flash) {
        if (announcements.stop(id)) flash.addFlashAttribute("successMessage", "Đã dừng gửi. Những email đã đi không thu hồi được.");
        else flash.addFlashAttribute("errorMessage", "Thông báo này đã gửi xong hoặc đã dừng.");
        return PAGE;
    }

    @PostMapping("/hide")
    public String hide(@RequestParam int id, RedirectAttributes flash) {
        announcements.hide(id);
        flash.addFlashAttribute("successMessage", "Đã gỡ thông báo khỏi web.");
        return PAGE;
    }

    /** For customers who refuse by phone or by replying to an email. */
    @PostMapping("/withdraw")
    public String withdraw(@RequestParam String email, RedirectAttributes flash) {
        var result = consents.withdraw(email.trim().toLowerCase(java.util.Locale.ROOT));
        if (result.isEmpty()) flash.addFlashAttribute("errorMessage", "Không tìm thấy tài khoản có email này.");
        else flash.addFlashAttribute("successMessage", result.get() ? "Đã ngừng gửi email quảng cáo cho khách này."
                : "Khách này vốn không nhận email quảng cáo.");
        return PAGE;
    }

    private String refuse(Model model, String message) {
        model.addAttribute("errorMessage", message);
        return show(model);
    }

    private String show(Model model) {
        return show(model, announcements.isAvailable() ? announcements.history() : List.of());
    }

    private String show(Model model, List<AnnouncementService.HistoryItem> history) {
        boolean available = announcements.isAvailable();
        model.addAttribute("available", available);
        if (!model.containsAttribute("form")) model.addAttribute("form", new AnnouncementRequest());
        // The review shows no form.
        model.addAttribute("movies", available && !model.containsAttribute("review") ? announcements.movies() : List.of());
        model.addAttribute("history", history);
        return "admin/announcements";
    }

    private static String name(HttpServletRequest request) {
        String name = attribute(request, "UserFullName");
        return name == null ? "bạn" : name;
    }

    private static String attribute(HttpServletRequest request, String key) {
        Object value = request.getSession().getAttribute(key);
        return value == null ? null : value.toString();
    }
}
