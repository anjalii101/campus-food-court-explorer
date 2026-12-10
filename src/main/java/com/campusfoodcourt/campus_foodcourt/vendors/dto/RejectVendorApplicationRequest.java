package com.campusfoodcourt.campus_foodcourt.vendors.dto;

import com.campusfoodcourt.campus_foodcourt.validation.InputText;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

/**
 * Rejects a PENDING application. The reason is shown to the applicant, so it must be meaningful: at least
 * {@value #MIN_REASON_LENGTH} characters once leading and trailing Unicode whitespace is removed, at most 1000. The
 * whitespace is removed before validation ({@link InputText#strip}), so the length rules apply to the stored value.
 */
public record RejectVendorApplicationRequest(
        @NotNull @PositiveOrZero Long version,
        @NotBlank @Size(max = 1000)
        @Pattern(regexp = "(?s)\\s*\\S.{" + (MIN_REASON_LENGTH - 2) + ",}\\S\\s*",
                message = "must contain at least " + MIN_REASON_LENGTH + " characters")
        String reason) {

    public static final int MIN_REASON_LENGTH = 10;

    public RejectVendorApplicationRequest {
        reason = InputText.strip(reason);
    }
}
