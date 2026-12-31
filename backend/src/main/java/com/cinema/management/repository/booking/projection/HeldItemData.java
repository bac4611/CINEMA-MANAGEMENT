package com.cinema.management.repository.booking.projection;

import java.math.BigDecimal;

/** A seat or a combo of a hold; for a seat the name is its code and the quantity 1. */
public record HeldItemData(boolean seat, Integer id, String name, BigDecimal unitPrice, int quantity) {
    public BigDecimal price() { return unitPrice.multiply(BigDecimal.valueOf(quantity)); }
}
