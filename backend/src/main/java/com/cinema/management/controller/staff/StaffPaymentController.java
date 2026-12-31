package com.cinema.management.controller.staff;

import com.cinema.management.service.payment.UnmatchedPaymentService;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.util.Map;

/** Transfers that did not become tickets. */
@Controller
public class StaffPaymentController {
    private static final int MAXIMUM_NOTE_LENGTH = 300;
    private final UnmatchedPaymentService payments;

    public StaffPaymentController(UnmatchedPaymentService payments) {
        this.payments = payments;
    }

    @GetMapping("/staff/payments")
    public String index(Model model) {
        model.addAttribute("open", payments.findOpen());
        model.addAttribute("resolved", payments.findRecentlyResolved());
        return "staff/payments";
    }

    /** Fetched after each staff page has loaded, so the badge does not slow the page down. */
    @GetMapping("/staff/payments/open-count")
    @ResponseBody
    public Map<String, Long> openCount() {
        return Map.of("count", payments.countOpen());
    }

    @PostMapping("/staff/resolve-payment")
    public String resolve(@RequestParam int id, @RequestParam String note,
                          @SessionAttribute("UserID") Integer staffId, RedirectAttributes flash) {
        String trimmed = note.trim();
        if (trimmed.isEmpty() || trimmed.length() > MAXIMUM_NOTE_LENGTH) {
            flash.addFlashAttribute("alertError", "Vui lòng ghi cách xử lý, tối đa " + MAXIMUM_NOTE_LENGTH + " ký tự.");
        } else if (payments.resolve(id, staffId, trimmed)) {
            flash.addFlashAttribute("alertSuccess", "Đã đánh dấu khoản tiền là đã xử lý.");
        } else {
            flash.addFlashAttribute("alertError", "Khoản tiền này không tồn tại hoặc đã được xử lý.");
        }
        return "redirect:/staff/payments";
    }
}
