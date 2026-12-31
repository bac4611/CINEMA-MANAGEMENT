package com.cinema.management.service.email;

import com.cinema.management.model.entity.announcement.Announcement;
import com.cinema.management.model.entity.announcement.Announcement.Kind;

import java.util.Arrays;
import java.util.Map;
import java.util.stream.Collectors;

import static com.cinema.management.service.email.EmailTemplate.escape;

/** What one person receives. Everything the admin wrote is text, never HTML. */
public record AnnouncementEmail(String subject, String html, Map<String, String> headers) {
    /** Decree 91/2020/ND-CP: advertising starts with this label and says how to refuse it on the web, by email and by phone. */
    private static final String ADVERTISING = "[QC] ";

    public static AnnouncementEmail of(Announcement announcement, String fullName, String baseUrl, String unsubscribeUrl,
                                       String phone) {
        boolean advertising = announcement.getKind() == Kind.EVENT;
        String banner = announcement.getImageUrl() == null ? "" : """
                <tr><td style="padding:0;"><img src="%s" width="560" alt="" style="display:block;border:0;width:100%%;height:auto;"></td></tr>
                """.formatted(escape(announcement.getImageUrl()));
        String paragraphs = Arrays.stream(announcement.getBody().strip().split("\\R\\s*\\R"))
                .map(paragraph -> """
                        <p style="margin:0 0 14px;font-size:16px;line-height:1.6;">%s</p>
                        """.formatted(escape(paragraph.strip()).replaceAll("\\R", "<br>")))
                .collect(Collectors.joining());
        String content = """
                <p style="margin:0 0 14px;font-size:16px;line-height:1.6;">Xin chào %s,</p>
                %s%s""".formatted(escape(fullName), paragraphs, announcement.getLinkPath() == null ? ""
                : "<div style=\"height:10px;\"></div>" + EmailTemplate.button(announcement.getLinkLabel(), baseUrl + announcement.getLinkPath()));
        String footer = advertising ? """
                Bạn nhận email này vì đã đồng ý nhận tin sự kiện và ưu đãi của COSMOS Cinema. Bạn có quyền từ chối tất cả tin quảng cáo của chúng tôi.<br>
                <a href="%s" style="color:#d6a079;text-decoration:underline;">Ngừng nhận email quảng cáo</a>, trả lời email này hoặc gọi %s.
                """.formatted(escape(unsubscribeUrl), escape(phone))
                : "Đây là thông báo về dịch vụ, gửi tới khách có tài khoản tại COSMOS Cinema.";
        return new AnnouncementEmail((advertising ? ADVERTISING : "") + announcement.getTitle().replaceAll("\\s+", " "),
                EmailTemplate.page(announcement.getTitle(), banner, content, footer),
                advertising ? Map.of("List-Unsubscribe", "<" + unsubscribeUrl + ">",
                        "List-Unsubscribe-Post", "List-Unsubscribe=One-Click") : Map.of());
    }

    /** Confirms a refusal once, without any advertising. */
    public static AnnouncementEmail unsubscribed(String fullName, String moment) {
        String content = """
                <p style="margin:0 0 14px;font-size:16px;line-height:1.6;">Xin chào %s,</p>
                <p style="margin:0;font-size:16px;line-height:1.6;">COSMOS Cinema đã nhận được yêu cầu ngừng nhận email quảng cáo của bạn lúc %s và ngừng gửi kể từ thời điểm đó. Bạn vẫn nhận được email về vé và tài khoản của mình.</p>
                """.formatted(escape(fullName), escape(moment));
        return new AnnouncementEmail("Đã ngừng gửi email quảng cáo", EmailTemplate.layout("Đã ngừng gửi email quảng cáo",
                content, "Email này xác nhận yêu cầu của bạn."), Map.of());
    }

    /** For the browser, where the attached logo cannot be found. */
    public String preview() { return html.replace("cid:" + EmailTemplate.LOGO_CONTENT_ID, "/images/common/cosmos.png"); }
}
