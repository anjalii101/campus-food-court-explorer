package com.campusfoodcourt.campus_foodcourt.common;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;

/**
 * Body of a state-changing request that only needs the version the client last saw (optimistic concurrency). A
 * version that is no longer current is answered with 409, so the client reloads instead of overwriting a change it
 * never saw.
 */
public record VersionRequest(@NotNull @PositiveOrZero Long version) {
}
