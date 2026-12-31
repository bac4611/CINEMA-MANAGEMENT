package com.cinema.management.controller.account;

import com.cinema.management.model.entity.account.User;
import com.cinema.management.service.authentication.GoogleAuthService;
import com.cinema.management.service.authentication.UserSignInService;
import com.cinema.management.service.booking.BookingSession;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Controller
@RequestMapping({"/GoogleAuth", "/google-auth"})
public class GoogleAuthController {
    private static final String RETURN_URL = "GoogleAuthReturnUrl";
    private static final String SELECTION = "GoogleAuthBookingSelection";

    private final GoogleAuthService google;
    private final UserSignInService signIn;

    public GoogleAuthController(GoogleAuthService google, UserSignInService signIn) {
        this.google = google;
        this.signIn = signIn;
    }

    @PostMapping({"/Login", "/login"})
    public String login(@RequestParam(required = false) String returnUrl,
                        HttpServletRequest request, RedirectAttributes flash) {
        if (!google.isEnabled()) {
            flash.addFlashAttribute("alertError", "Đăng nhập Google chưa được cấu hình.");
            return "redirect:/account/login";
        }
        var session = request.getSession(true);
        if (isLocalUrl(returnUrl)) session.setAttribute(RETURN_URL, returnUrl);
        else session.removeAttribute(RETURN_URL);
        String selection = request.getParameter("selection");
        session.setAttribute(SELECTION, selection != null && selection.matches("[0-9a-f]{8}") ? selection : null);
        return "redirect:/oauth2/authorization/google";
    }

    @GetMapping({"/Callback", "/callback"})
    public String callback(@RequestParam(required = false) String remoteError,
                           @org.springframework.security.core.annotation.AuthenticationPrincipal OAuth2User principal,
                           HttpServletRequest request, HttpServletResponse response,
                           RedirectAttributes flash) {
        if (remoteError != null && !remoteError.isBlank()) {
            clearTemporaryAuthentication(request, response);
            flash.addFlashAttribute("alertError", "Đăng nhập Google thất bại. Vui lòng thử lại.");
            return "redirect:/account/login";
        }
        if (principal == null) {
            clearTemporaryAuthentication(request, response);
            flash.addFlashAttribute("alertError", "Không đọc được thông tin đăng nhập Google.");
            return "redirect:/account/login";
        }
        var result = google.authenticate(principal.getAttributes());
        if (result.status() != GoogleAuthService.Status.SUCCESS || result.user() == null) {
            clearTemporaryAuthentication(request, response);
            flash.addFlashAttribute("alertError", result.message());
            return "redirect:/account/login";
        }
        User user = result.user();
        String returnUrl = sessionValue(request, RETURN_URL);
        String selection = sessionValue(request, SELECTION);
        signIn.signIn(request, response, user, true);
        request.getSession().removeAttribute(RETURN_URL);
        request.getSession().removeAttribute(SELECTION);
        flash.addFlashAttribute("alertSuccess", "Đăng nhập Google thành công. Xin chào " + user.getFullName() + ".");
        return switch (user.getRole()) {
            case "Admin" -> {
                BookingSession.clearSelections(request.getSession());
                yield "redirect:/admin";
            }
            case "Staff" -> {
                BookingSession.clearSelections(request.getSession());
                yield "redirect:/staff";
            }
            default -> {
                if (selection != null) {
                    flash.addAttribute("selection", selection);
                    yield "redirect:/booking/continue";
                }
                yield isLocalUrl(returnUrl) ? "redirect:" + returnUrl : "redirect:/home";
            }
        };
    }

    private void clearTemporaryAuthentication(HttpServletRequest request, HttpServletResponse response) {
        SecurityContextHolder.clearContext();
        var empty = SecurityContextHolder.createEmptyContext();
        new HttpSessionSecurityContextRepository().saveContext(empty, request, response);
        var session = request.getSession(false);
        if (session != null) session.removeAttribute(RETURN_URL);
    }

    private String sessionValue(HttpServletRequest request, String key) {
        var session = request.getSession(false);
        Object value = session == null ? null : session.getAttribute(key);
        return value == null ? null : value.toString();
    }

    private boolean isLocalUrl(String value) {
        // Browsers drop control characters and read a backslash as a slash, so "/<tab>/host" would leave this site.
        return value != null && value.startsWith("/") && !value.startsWith("//")
                && value.chars().noneMatch(character -> character == '\\' || Character.isISOControl(character))
                && !value.toLowerCase(java.util.Locale.ROOT).matches("/(admin|staff)([/?#].*)?");
    }
}
