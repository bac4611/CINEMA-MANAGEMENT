package com.cinema.management.service.booking;

/** Published once per order, in the transaction that turns the paid hold into tickets. */
public record BookingPaid(int userId, int bookingId) { }
