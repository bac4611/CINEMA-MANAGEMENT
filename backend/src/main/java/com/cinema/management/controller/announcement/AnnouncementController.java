package com.cinema.management.controller.announcement;

import com.cinema.management.service.announcement.*;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.*;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.time.Duration;
import java.util.List;

@Controller
public class AnnouncementController {
    private final AnnouncementBoard board;
    private final MarketingConsentService consents;

    public AnnouncementController(AnnouncementBoard board, MarketingConsentService consents) {
        this.board = board;
        this.consents = consents;
    }

    /** The same for everybody, so it may be kept by the browser for a moment. */
    @GetMapping("/announcements")
    @ResponseBody
    public ResponseEntity<List<AnnouncementBoard.Item>> latest() {
        return ResponseEntity.ok().cacheControl(CacheControl.maxAge(Duration.ofMinutes(1))).body(board.latest());
    }

    @PostMapping("/account/marketing-consent")
    public String change(@RequestParam boolean agree, HttpServletRequest request, RedirectAttributes flash) {
        if (!(request.getSession().getAttribute("UserID") instanceof Integer userId)) return "redirect:/account/login";
        consents.change(userId, agree);
        flash.addFlashAttribute("successMessage", agree ? "Bạn sẽ nhận email về sự kiện và ưu đãi của COSMOS Cinema."
                : "Đã ngừng gửi email quảng cáo cho bạn.");
        return "redirect:/account/profile";
    }

    /** Only asks: some mail programs open every link of an email in advance. */
    @GetMapping("/email/unsubscribe")
    public String ask(@RequestParam(defaultValue = "") String token, Model model) {
        model.addAttribute("token", consents.readToken(token).isPresent() ? token : null);
        return "account/unsubscribe";
    }

    /** Also called by mail programs when the reader presses their own unsubscribe button. */
    @PostMapping("/email/unsubscribe")
    public String unsubscribe(@RequestParam(defaultValue = "") String token, Model model) {
        var userId = consents.readToken(token);
        userId.ifPresent(id -> consents.change(id, false));
        model.addAttribute("done", userId.isPresent());
        return "account/unsubscribe";
    }
}
