package com.cinema.management.model.viewmodel.staff;

import lombok.*;

@Getter @Setter @NoArgsConstructor
public class StaffHallViewModel {
    private int roomId; private String roomName = ""; private int seatCount; private int reservationCount;
}

