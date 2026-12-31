package com.cinema.management.model.viewmodel.booking;
import lombok.*; import java.math.BigDecimal;
@Getter @Setter @NoArgsConstructor
public class SeatChoiceViewModel {
    private int seatId; private String seatCode = ""; private String seatType = "";
    /** Occupied seats are sold, unless another customer is only holding them. */
    private boolean occupied; private boolean heldByOther; private boolean selected; private BigDecimal price = BigDecimal.ZERO;
}

