package com.cinema.management.service.email;

import org.springframework.web.util.HtmlUtils;

/**
 * Shared COSMOS layout for all emails, using the colors of auth.css and footer.css.
 * Email clients ignore stylesheets and web fonts, hence the tables and inline styles.
 */
public final class EmailTemplate {
    /** SpringEmailSender attaches the logo under this id, so it shows without loading remote images. */
    static final String LOGO_CONTENT_ID = "cosmos-logo";

    private EmailTemplate() {
    }

    /** An email whose link carries a one-time token; the link is also printed in case the button fails. */
    public static String action(String title, String fullName, String message, String buttonLabel,
                                String link, String note, String disclaimer) {
        String fallback = """
                <p style="margin:14px 0 0;font-size:13px;line-height:1.6;color:#b6a69c;">Nút không hoạt động? Mở liên kết này:<br>
                <a href="%1$s" style="color:#d6a079;text-decoration:underline;word-break:break-all;">%1$s</a></p>
                """.formatted(escape(link));
        return render(title, fullName, message, buttonLabel, link, note, fallback, disclaimer);
    }

    /** An informational email with a button but no printed link. */
    public static String notice(String title, String fullName, String message, String buttonLabel,
                                String link, String note, String disclaimer) {
        return render(title, fullName, message, buttonLabel, link, note, "", disclaimer);
    }

    private static String render(String title, String fullName, String message, String buttonLabel,
                                 String link, String note, String fallbackHtml, String disclaimer) {
        String content = """
                <p style="margin:0 0 12px;font-size:16px;line-height:1.6;">Xin chào %s,</p>
                <p style="margin:0 0 26px;font-size:16px;line-height:1.6;">%s</p>
                %s
                <p style="margin:22px 0 0;font-size:14px;line-height:1.6;color:#d6a079;">%s</p>
                %s""".formatted(escape(fullName), escape(message), button(buttonLabel, link), escape(note), fallbackHtml);
        return layout(title, content, disclaimer);
    }

    static String button(String label, String link) {
        return """
                <table role="presentation" width="100%%" cellpadding="0" cellspacing="0" border="0">
                <tr><td align="center" bgcolor="#d6a079" style="background-color:#d6a079;border-radius:6px;">
                <a href="%s" style="display:block;padding:15px;font-size:16px;line-height:1.25;font-weight:700;color:#301400;text-decoration:none;">%s</a>
                </td></tr>
                </table>""".formatted(escape(link), escape(label));
    }

    /** The content is HTML: everything in it that comes from users or the database must already be escaped. */
    static String layout(String title, String contentHtml, String disclaimer) {
        return page(title, "", contentHtml, escape(disclaimer));
    }

    /** The banner is shown between the logo and the title. Banner, content and footer are HTML, like above. */
    static String page(String title, String bannerHtml, String contentHtml, String footerHtml) {
        return """
                <!DOCTYPE html>
                <html lang="vi">
                <head>
                <meta charset="UTF-8">
                <meta name="viewport" content="width=device-width, initial-scale=1">
                <meta name="color-scheme" content="dark">
                <title>%1$s</title>
                </head>
                <body style="margin:0;padding:0;background-color:#15110f;">
                <table role="presentation" width="100%%" cellpadding="0" cellspacing="0" border="0" bgcolor="#15110f" style="background-color:#15110f;">
                <tr><td align="center" style="padding:24px 14px;">
                <table role="presentation" width="100%%" cellpadding="0" cellspacing="0" border="0" bgcolor="#201714" style="max-width:560px;background-color:#201714;border:1px solid #44362f;border-radius:8px;border-collapse:separate;overflow:hidden;font-family:Helvetica,Arial,sans-serif;">
                <tr><td align="center" bgcolor="#151515" style="padding:18px;background-color:#151515;border-bottom:2px solid #8b5e3c;border-radius:8px 8px 0 0;">
                <img src="cid:%2$s" width="196" height="101" alt="COSMOS Cinema" style="display:block;border:0;width:196px;height:101px;color:#e1c194;font-size:20px;font-weight:700;">
                </td></tr>
                %5$s<tr><td style="padding:30px 26px 28px;color:#ffede3;">
                <h1 style="margin:0 0 18px;font-size:26px;line-height:1.25;color:#e1c194;">%1$s</h1>
                %3$s
                </td></tr>
                <tr><td bgcolor="#171510" style="padding:18px 26px;background-color:#171510;border-top:1px solid #44362f;border-radius:0 0 8px 8px;font-size:13px;line-height:1.6;color:#b6afa3;">%4$s<br>Công ty TNHH COSMOS CINEMA</td></tr>
                </table>
                </td></tr>
                </table>
                </body>
                </html>
                """.formatted(escape(title), LOGO_CONTENT_ID, contentHtml, footerHtml, bannerHtml);
    }

    static String escape(String value) {
        return HtmlUtils.htmlEscape(value, "UTF-8");
    }
}
