package com.cinema.management.service.email;

import com.cinema.management.model.entity.booking.Booking;
import com.cinema.management.model.entity.booking.BookingCombo;
import com.cinema.management.model.entity.booking.Ticket;
import com.cinema.management.model.entity.theater.Room;
import com.cinema.management.model.entity.theater.Showtime;
import com.cinema.management.util.Vietnam;

import java.math.BigDecimal;
import java.time.format.DateTimeFormatter;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;

import static com.cinema.management.service.email.EmailTemplate.escape;

/** What a customer receives once an order is paid: the same details as on the page shown after the payment. */
record TicketEmail(String recipient, String subject, String html) {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");

    static TicketEmail of(Booking booking, String profileUrl) {
        List<Ticket> tickets = booking.getTickets().stream()
                .sorted(Comparator.comparing(ticket -> ticket.getSeat().getSeatCode())).toList();
        Showtime showtime = tickets.getFirst().getShowtime();
        String title = showtime.getMovie().getTitle();
        String room = showtime.getRoom().getRoomName();
        String time = showtime.getStartTime().format(TIME);
        String seats = tickets.stream().map(ticket -> ticket.getSeat().getSeatCode()).collect(Collectors.joining(", "));

        String showing = """
                <table role="presentation" width="100%%" cellpadding="0" cellspacing="0" border="0" bgcolor="#2a1f1a" style="background-color:#2a1f1a;border-radius:8px;border-collapse:separate;">
                <tr><td style="padding:20px 20px 12px;">
                <p style="margin:0 0 10px;font-size:20px;line-height:1.35;font-weight:700;color:#ffede3;">%s</p>
                <table role="presentation" width="100%%" cellpadding="0" cellspacing="0" border="0">
                %s</table>
                </td></tr>
                </table>
                """.formatted(escape(title), fact("Ngày chiếu", Vietnam.date(showtime.getDate())) + fact("Giờ chiếu", time)
                + fact("Phòng", room) + fact("Định dạng", Room.formatOf(room)) + fact("Ghế", seats));

        BigDecimal combos = BigDecimal.ZERO;
        StringBuilder lines = new StringBuilder();
        for (BookingCombo item : booking.getBookingCombos()) {
            BigDecimal price = item.getUnitPrice().multiply(BigDecimal.valueOf(item.getQuantity()));
            combos = combos.add(price);
            lines.append(amount(item.getQuantity() + " × " + item.getCombo().getComboName(), price));
        }
        lines.insert(0, amount(tickets.size() + " vé xem phim", booking.getTotalAmount().subtract(combos)));

        String content = """
                <p style="margin:0 0 12px;font-size:16px;line-height:1.6;">Xin chào %s,</p>
                <p style="margin:0 0 24px;font-size:16px;line-height:1.6;">COSMOS Cinema đã nhận được tiền cho đơn <strong style="color:#d6a079;">#%06d</strong>. Đây là vé của bạn.</p>
                %s
                <h2 style="margin:26px 0 10px;font-size:16px;line-height:1.4;color:#e1c194;">Mã vé</h2>
                <table role="presentation" width="100%%" cellpadding="0" cellspacing="0" border="0" style="border-collapse:separate;">
                %s</table>
                <h2 style="margin:18px 0 10px;font-size:16px;line-height:1.4;color:#e1c194;">Chi tiết thanh toán</h2>
                <table role="presentation" width="100%%" cellpadding="0" cellspacing="0" border="0">
                %s<tr><td style="padding:14px 0 4px;border-top:1px solid #44362f;font-size:15px;color:#b6a69c;">Tổng thanh toán</td><td align="right" style="padding:14px 0 4px;border-top:1px solid #44362f;font-size:22px;font-weight:700;color:#d6a079;white-space:nowrap;">%s</td></tr>
                <tr><td style="padding:7px 0 24px;font-size:13px;color:#b6a69c;">Thanh toán lúc</td><td align="right" style="padding:7px 0 24px;font-size:13px;color:#b6a69c;">%s</td></tr>
                </table>
                %s
                <p style="margin:22px 0 0;font-size:14px;line-height:1.6;color:#d6a079;">Vui lòng mang theo mã vé khi đến rạp. Không chia sẻ mã vé cho người khác.</p>
                """.formatted(escape(booking.getUser().getFullName()), booking.getBookingId(), showing,
                tickets.stream().map(TicketEmail::code).collect(Collectors.joining()), lines,
                Vietnam.money(booking.getTotalAmount()), Vietnam.moment(booking.getBookingDate()),
                EmailTemplate.button("Xem vé của tôi", profileUrl));
        return new TicketEmail(booking.getUser().getEmail(),
                "Vé xem phim " + title.replaceAll("\\s+", " ") + ", " + time + " ngày "
                        + showtime.getDate().format(DateTimeFormatter.ofPattern("dd/MM/yyyy")),
                EmailTemplate.layout("Thanh toán thành công", content, "Bạn nhận được email này vì đã đặt vé tại COSMOS Cinema."));
    }

    private static String fact(String label, String value) {
        return """
                <tr><td width="112" valign="top" style="padding:9px 0;font-size:14px;line-height:1.5;color:#b6a69c;">%s</td><td align="right" style="padding:9px 0;font-size:15px;line-height:1.5;font-weight:700;color:#ffede3;">%s</td></tr>
                """.formatted(label, escape(value));
    }

    private static String code(Ticket ticket) {
        return """
                <tr><td bgcolor="#171210" style="padding:12px 14px;background-color:#171210;border:1px solid #44362f;border-radius:6px;"><span style="font-size:13px;font-weight:700;color:#d6a079;">Ghế %s</span><br><span style="font-family:Consolas,Menlo,monospace;font-size:13px;line-height:1.7;color:#ffede3;word-break:break-all;">%s</span></td></tr>
                <tr><td height="8" style="font-size:0;line-height:8px;">&nbsp;</td></tr>
                """.formatted(escape(ticket.getSeat().getSeatCode()), escape(ticket.getTicketCode()));
    }

    private static String amount(String label, BigDecimal value) {
        return """
                <tr><td style="padding:7px 0;font-size:15px;line-height:1.5;color:#d4c8c0;">%s</td><td align="right" style="padding:7px 0;font-size:15px;line-height:1.5;color:#ffede3;white-space:nowrap;">%s</td></tr>
                """.formatted(escape(label), Vietnam.money(value));
    }
}
