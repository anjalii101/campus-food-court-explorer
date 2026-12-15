package com.campusfoodcourt.campus_foodcourt.menu.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;

/** Switches a dish on or off. Independent of stock: a dish can be switched off while units remain, and vice versa. */
public record DishAvailabilityRequest(
        @NotNull @PositiveOrZero Long version,
        @NotNull Boolean available) {
}
