package com.cinema.management.controller.account;

import com.cinema.management.model.dto.request.LoginRequest;
import com.cinema.management.model.dto.request.ProfileRequest;
import com.cinema.management.model.viewmodel.account.AuthViewModel;
import com.cinema.management.model.viewmodel.account.ForgotPasswordViewModel;
import com.cinema.management.model.viewmodel.account.ResetPasswordViewModel;
import com.cinema.management.service.account.AccountService;
import com.cinema.management.service.account.EmailChangeService;
import com.cinema.management.service.announcement.MarketingConsentService;
import com.cinema.management.service.authentication.AccountTurnstile;
import com.cinema.management.service.authentication.UserSignInService;
import com.cinema.management.service.booking.BookingSession;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.Validator;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataAccessException;
import org.springframework.mail.MailException;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.WebAttributes;
import org.springframework.security.web.csrf.CsrfException;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import org.springframework.web.util.UriComponentsBuilder;

import java.util.function.BiFunction;

/** MVC endpoints. Business rules, persistence, password hashing and email delivery live in AccountService. */
@Controller
public class AccountController {
    private static final Logger log = LoggerFactory.getLogger(AccountController.class);
    private final AccountService accounts;
    private final UserSignInService signIn;
    private final Validator validator;
    private final AccountTurnstile turnstile;
    private final EmailChangeService emailChange;
    private final MarketingConsentService consents;
    private final String publicUrl;

    public AccountController(AccountService accounts, UserSignInService signIn, Validator validator,
                             AccountTurnstile turnstile, EmailChangeService emailChange,
                             MarketingConsentService consents,
                             @Value("${cinema.public-base-url:http://localhost:8080}") String publicUrl) {
        this.accounts = accounts;
        this.signIn = signIn;
        this.validator = validator;
        this.turnstile = turnstile;
        this.emailChange = emailChange;
        this.consents = consents;
        this.publicUrl = publicUrl;
    }

    @ModelAttribute("turnstileSiteKey")
    public String turnstileSiteKey() {
        return turnstile.siteKey();
    }

    /** The movie or showtime picked before signing in, if this session still has one. */
    @ModelAttribute("bookingSelection")
    public String bookingSelection(HttpServletRequest request) {
        return BookingSession.findSelection(request, request.getParameter("selection"))
                .map(BookingSession.PendingBookingSelection::key).orElse(null);
    }

    @GetMapping("/account/login")
    public String login(Model model) {
        model.addAttribute("login", new LoginRequest());
        populateAuthView(model, null);
        return "account/login";
    }

    @PostMapping({"/account/login", "/Account/Login", "/Account/login", "/account/Login"})
    public String login(@ModelAttribute("login") LoginRequest form, BindingResult errors,
                        Model model, HttpServletRequest request, HttpServletResponse response,
                        RedirectAttributes flash) {
        boolean passwordless = accounts.isDevelopmentPasswordlessLogin(form.getEmail());
        validator.validate(form).forEach(error -> {
            String field = error.getPropertyPath().toString();
            if (!(passwordless && "password".equals(field))) {
                errors.rejectValue(field, "invalid", error.getMessage());
            }
        });
        populateAuthView(model, null);
        if (errors.hasErrors()) {
            return "account/login";
        }
        if (!turnstile.verify(request.getParameter("cf-turnstile-response"))) {
            errors.reject("turnstile.failed", AccountTurnstile.ERROR_MESSAGE);
            return "account/login";
        }
        var result = accounts.authenticate(form, true);
        if (result.status() != AccountService.LoginStatus.SUCCESS) {
            String message = switch (result.status()) {
                case INACTIVE -> "Tài khoản đã bị khóa.";
                case EMAIL_UNCONFIRMED -> "Vui lòng xác minh email trước khi đăng nhập.";
                default -> "Sai email hoặc mật khẩu.";
            };
            errors.reject("login.failed", message);
            model.addAttribute("alertError", message);
            if (result.status() == AccountService.LoginStatus.EMAIL_UNCONFIRMED) {
                populateAuthView(model, result.user().getEmail());
            }
            return "account/login";
        }
        signIn.signIn(request, response, result.user(), form.isRememberMe());
        flash.addFlashAttribute("alertSuccess", "Đăng nhập thành công! Xin chào " + result.user().getFullName());
        // Only the key of a server-side selection comes from the form, never an address to go to.
        return switch (result.user().getRole()) {
            case "Admin" -> {
                BookingSession.clearSelections(request.getSession());
                yield "redirect:/admin";
            }
            case "Staff" -> {
                BookingSession.clearSelections(request.getSession());
                yield "redirect:/staff";
            }
            default -> {
                String selection = request.getParameter("selection");
                if (selection == null || !selection.matches("[0-9a-f]{8}")) yield "redirect:/home";
                flash.addAttribute("selection", selection);
                yield "redirect:/booking/continue";
            }
        };
    }

    @PostMapping({"/account/logout", "/Account/Logout", "/Account/logout", "/account/Logout"})
    public String logout(HttpServletRequest request, RedirectAttributes flash) {
        var session = request.getSession(false);
        if (session != null) {
            session.invalidate();
        }
        SecurityContextHolder.clearContext();
        flash.addFlashAttribute("alertSuccess", "Bạn đã đăng xuất thành công.");
        return "redirect:/account/login";
    }

    // Security forwards denied requests with the original HTTP method. This
    // read-only error view must also render POST/PUT/etc., preserving status 403.
    @RequestMapping("/account/access-denied")
    public String accessDenied(HttpServletRequest request, Model model) {
        model.addAttribute("csrfError", request.getAttribute(WebAttributes.ACCESS_DENIED_403) instanceof CsrfException);
        return "account/access-denied";
    }

    @GetMapping("/account/register")
    public String register(Model model) {
        model.addAttribute("register", new AuthViewModel());
        populateAuthView(model, null);
        return "account/register";
    }

    @PostMapping({"/account/register", "/Account/Register", "/Account/register", "/account/Register"})
    public String register(@Valid @ModelAttribute("register") AuthViewModel form, BindingResult errors,
                           Model model, RedirectAttributes flash, HttpServletRequest request) {
        populateAuthView(model, null);
        if (errors.hasErrors()) {
            return "account/register";
        }
        if (!turnstile.verify(request.getParameter("cf-turnstile-response"))) {
            model.addAttribute("alertError", AccountTurnstile.ERROR_MESSAGE);
            return "account/register";
        }
        var result = accounts.register(form, emailLink(publicUrl, "confirm-email"));
        if (form.isMarketingRefused() && (result.status() == AccountService.RegistrationStatus.CREATED
                || result.status() == AccountService.RegistrationStatus.VERIFICATION_EMAIL_FAILED)) {
            try {
                consents.refuseAtRegistration(result.email());
            } catch (RuntimeException exception) {
                // The account exists already; the customer can still refuse on the profile page or in any such email.
                log.warn("Could not save that a new customer refuses advertising ({})", exception.getClass().getSimpleName());
            }
        }
        if (accounts.isDevelopment() && result.status() == AccountService.RegistrationStatus.CREATED) {
            flash.addFlashAttribute("alertSuccess",
                    "Đăng ký thành công. Tài khoản dev đã được xác minh tự động, bạn có thể đăng nhập ngay.");
            return "redirect:/account/login";
        }
        switch (result.status()) {
            case DUPLICATE_ACCOUNT -> {
                errors.rejectValue("email", "account.duplicate", "Tài khoản đã tồn tại.");
                return "account/register";
            }
            case FAILED -> {
                model.addAttribute("alertError", "Chưa tạo được tài khoản, vui lòng thử lại.");
                return "account/register";
            }
            case CREATED -> flash.addFlashAttribute("alertSuccess", "Đăng ký thành công. Vui lòng kiểm tra email xác minh.");
            case VERIFICATION_EMAIL_FAILED -> flash.addFlashAttribute("alertError",
                    "Tài khoản đã được tạo nhưng chưa gửi được email xác minh. Vui lòng thử gửi lại.");
        }
        return verificationSent(result.email(), flash);
    }

    @GetMapping("/account/email-verification-sent")
    public String emailVerificationSent(@RequestParam(defaultValue = "") String email, Model model) {
        model.addAttribute("email", email);
        return "account/email-verification-sent";
    }

    @GetMapping("/account/forgot-password")
    public String forgotPassword(Model model) {
        model.addAttribute("forgotPassword", new ForgotPasswordViewModel());
        return "account/forgot-password";
    }

    @PostMapping({"/account/forgot-password", "/Account/ForgotPassword", "/Account/forgot-password", "/account/ForgotPassword"})
    public String forgotPassword(@Valid @ModelAttribute("forgotPassword") ForgotPasswordViewModel form,
                                 BindingResult errors, HttpServletRequest request) {
        if (errors.hasErrors()) {
            return "account/forgot-password";
        }
        if (!turnstile.verify(request.getParameter("cf-turnstile-response"))) {
            errors.reject("turnstile.failed", AccountTurnstile.ERROR_MESSAGE);
            return "account/forgot-password";
        }
        accounts.forgotPassword(form.getEmail(), emailLink(publicUrl, "reset-password"));
        return "redirect:/account/forgot-password-confirmation";
    }

    @GetMapping("/account/forgot-password-confirmation")
    public String forgotPasswordConfirmation() {
        return "account/forgot-password-confirmation";
    }

    @GetMapping("/account/reset-password")
    public String resetPassword(@RequestParam Integer userId,
                                @RequestParam(defaultValue = "") String token, Model model) {
        var form = new ResetPasswordViewModel();
        form.setUserId(userId);
        form.setToken(token);
        model.addAttribute("resetPassword", form);
        if (!accounts.isPasswordResetTokenValid(userId, token)) {
            var errors = new BeanPropertyBindingResult(form, "resetPassword");
            errors.reject("token.invalid", "Liên kết đặt lại mật khẩu không hợp lệ hoặc đã hết hạn.");
            model.addAttribute(BindingResult.MODEL_KEY_PREFIX + "resetPassword", errors);
        }
        return "account/reset-password";
    }

    @PostMapping({"/account/reset-password", "/Account/ResetPassword", "/Account/reset-password", "/account/ResetPassword"})
    public String resetPassword(@Valid @ModelAttribute("resetPassword") ResetPasswordViewModel form,
                                BindingResult errors, RedirectAttributes flash) {
        if (errors.hasErrors()) {
            return "account/reset-password";
        }
        if (!accounts.resetPassword(form)) {
            errors.reject("token.invalid", "Liên kết đặt lại mật khẩu không hợp lệ hoặc đã hết hạn.");
            return "account/reset-password";
        }
        flash.addFlashAttribute("alertSuccess", "Đặt lại mật khẩu thành công. Vui lòng đăng nhập bằng mật khẩu mới.");
        return "redirect:/account/reset-password-confirmation";
    }

    @GetMapping("/account/reset-password-confirmation")
    public String resetPasswordConfirmation() {
        return "account/reset-password-confirmation";
    }

    @GetMapping("/account/confirm-email")
    public String confirmEmail(@RequestParam Integer userId, @RequestParam(defaultValue = "") String token,
                               RedirectAttributes flash) {
        boolean confirmed = accounts.confirmEmail(userId, token);
        flash.addFlashAttribute(confirmed ? "alertSuccess" : "alertError", confirmed
                ? "Xác minh email thành công. Bạn có thể đăng nhập."
                : "Liên kết xác minh email không hợp lệ hoặc đã hết hạn.");
        return "redirect:/account/login";
    }

    @PostMapping({"/account/resend-verification-email", "/Account/ResendVerificationEmail", "/Account/resend-verification-email", "/account/ResendVerificationEmail"})
    public String resendVerificationEmail(@RequestParam(defaultValue = "") String email,
                                          HttpServletRequest request, RedirectAttributes flash) {
        if (!turnstile.verify(request.getParameter("cf-turnstile-response"))) {
            flash.addFlashAttribute("alertError", AccountTurnstile.ERROR_MESSAGE);
            return verificationSent(email, flash);
        }
        var result = accounts.resendVerificationEmail(email, emailLink(publicUrl, "confirm-email"));
        String message = switch (result.status()) {
            case MISSING_EMAIL -> "Vui lòng nhập email để gửi lại xác minh.";
            case USER_NOT_FOUND -> "Nếu email tồn tại, hệ thống sẽ gửi lại email xác minh.";
            case ALREADY_CONFIRMED -> "Email này đã được xác minh. Bạn có thể đăng nhập.";
            case INACTIVE -> "Tài khoản của bạn đã bị khóa.";
            case COOLDOWN -> "Vui lòng đợi một chút trước khi gửi lại email xác minh.";
            case SENT -> "Đã gửi lại email xác minh. Vui lòng kiểm tra hộp thư.";
            case FAILED -> "Chưa gửi được email xác minh. Vui lòng thử lại sau.";
        };
        boolean success = switch (result.status()) {
            case SENT, USER_NOT_FOUND, ALREADY_CONFIRMED -> true;
            default -> false;
        };
        flash.addFlashAttribute(success ? "alertSuccess" : "alertError", message);
        return switch (result.status()) {
            case MISSING_EMAIL, USER_NOT_FOUND, ALREADY_CONFIRMED, INACTIVE -> "redirect:/account/login";
            default -> verificationSent(result.email(), flash);
        };
    }

    @GetMapping("/account/profile")
    public String profile(HttpServletRequest request, HttpServletResponse response, Model model) {
        response.setHeader("Cache-Control", "no-store");
        Integer userId = currentUserId(request);
        if (userId == null) {
            return "redirect:/account/login";
        }
        var profile = accounts.loadProfile(userId).orElse(null);
        if (profile == null) {
            return "redirect:/account/login";
        }
        var form = new ProfileRequest();
        form.setFullName(profile.fullName());
        form.setPhoneNumber(profile.phoneNumber());
        form.setDateOfBirth(profile.dateOfBirth());
        model.addAttribute("profile", form);
        model.addAttribute("user", profile);
        addConsent(userId, model);
        return "account/profile";
    }

    /** Null hides the choice: only customers can receive advertising, and only once its table exists. */
    private void addConsent(int userId, Model model) {
        if (consents.isAvailable()) model.addAttribute("marketingConsent", consents.receives(userId));
    }

    @PostMapping({"/account/profile", "/Account/Profile", "/Account/profile", "/account/Profile"})
    public String profile(@Valid @ModelAttribute("profile") ProfileRequest form, BindingResult errors,
                          HttpServletRequest request, HttpServletResponse response, Model model,
                          RedirectAttributes flash) {
        response.setHeader("Cache-Control", "no-store");
        Integer userId = currentUserId(request);
        if (userId == null) {
            return "redirect:/account/login";
        }
        if (errors.hasErrors()) {
            model.addAttribute("user", accounts.loadProfile(userId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND)));
            addConsent(userId, model);
            model.addAttribute("alertError", "Vui lòng kiểm tra thông tin hồ sơ.");
            return "account/profile";
        }
        if (!accounts.updateProfile(userId, form)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        request.getSession().setAttribute("UserFullName", form.getFullName().trim());
        flash.addFlashAttribute("successMessage", "Cập nhật thông tin thành công.");
        return "redirect:/account/profile";
    }

    @PostMapping("/account/change-email")
    public String requestEmailChange(
            @RequestParam("newEmail") @NotBlank @Email @Size(max = 200) String newEmail,
            HttpServletRequest request, RedirectAttributes flash) {
        Integer userId = currentUserId(request);
        if (userId == null) return "redirect:/account/login";
        if (!signIn.wasRecentlyAuthenticated(request.getSession(false))) {
            flash.addFlashAttribute("alertError", "Vui lòng đăng xuất và đăng nhập lại trước khi đổi email.");
            return "redirect:/account/profile";
        }
        try {
            boolean sent = emailChange.request(userId, newEmail);
            if (sent) {
                flash.addFlashAttribute("alertSuccess", "Hãy kiểm tra email mới để xác nhận thay đổi.");
            } else {
                flash.addFlashAttribute("alertError", "Không thể dùng địa chỉ email này.");
            }
        } catch (DataAccessException | MailException | java.util.concurrent.CompletionException exception) {
            flash.addFlashAttribute("alertError", "Chưa gửi được email xác nhận. Vui lòng thử lại sau.");
        }
        return "redirect:/account/profile";
    }

    @GetMapping("/account/confirm-email-change")
    public String emailChangeConfirmation(@RequestParam String token, HttpServletRequest request,
                                          HttpServletResponse response, Model model) {
        if (currentUserId(request) == null) return "redirect:/account/login";
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("Referrer-Policy", "no-referrer");
        model.addAttribute("token", token);
        return "account/confirm-email-change";
    }

    @PostMapping("/account/confirm-email-change")
    public String confirmEmailChange(@RequestParam String token, HttpServletRequest request,
                                     RedirectAttributes flash) {
        Integer userId = currentUserId(request);
        if (userId == null) return "redirect:/account/login";
        try {
            if (emailChange.confirm(userId, token)) {
                request.getSession(false).invalidate();
                SecurityContextHolder.clearContext();
                flash.addFlashAttribute("alertSuccess", "Đã đổi email. Vui lòng đăng nhập lại.");
                return "redirect:/account/login";
            }
        } catch (DataAccessException exception) {
            flash.addFlashAttribute("alertError", "Chưa đổi được email. Vui lòng gửi yêu cầu mới.");
            return "redirect:/account/profile";
        }
        flash.addFlashAttribute("alertError", "Liên kết hết hạn, đã được sử dụng hoặc không khớp với tài khoản.");
        return "redirect:/account/profile";
    }

    private Integer currentUserId(HttpServletRequest request) {
        var session = request.getSession(false);
        return session != null && session.getAttribute("UserID") instanceof Integer id ? id : null;
    }

    private void populateAuthView(Model model, String email) {
        model.addAttribute("showDevelopmentPasswordlessLoginMessage", accounts.isDevelopment());
        model.addAttribute("googleLoginEnabled", accounts.isGoogleLoginEnabled());
        model.addAttribute("unconfirmedEmail", email);
    }

    private String verificationSent(String email, RedirectAttributes flash) {
        flash.addAttribute("email", email);
        return "redirect:/account/email-verification-sent";
    }

    // Emailed links carry secret tokens, so their origin must come from configuration, never from
    // the request: Host and X-Forwarded-Host are client-controlled.
    static BiFunction<Integer, String, String> emailLink(String publicUrl, String action) {
        return (userId, token) -> UriComponentsBuilder.fromUriString(publicUrl)
                .pathSegment("account", action).queryParam("userId", userId).queryParam("token", token)
                .build().encode().toUriString();
    }
}
