package com.campusfoodcourt.campus_foodcourt.outlets.dto;

import com.campusfoodcourt.campus_foodcourt.validation.ContactPatterns;
import com.campusfoodcourt.campus_foodcourt.validation.InputText;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

/**
 * Replaces the vendor-editable details of their own outlet (PUT semantics: omitted optional fields are cleared).
 * Only these fields exist, so a vendor cannot change the owner, the administrative status, the manual-closure flag
 * (separate endpoints), ids or timestamps. Leading and trailing Unicode whitespace is removed before validation
 * ({@link InputText#strip}), so a whitespace-only name or location is a 400.
 */
public record UpdateOutletDetailsRequest(
        @NotNull @PositiveOrZero Long version,
        @NotBlank @Size(max = 100) String name,
        @Size(max = 1000) String description,
        @NotBlank @Size(max = 200) String location,
        @Size(max = 20) @Pattern(regexp = ContactPatterns.PHONE, message = ContactPatterns.PHONE_MESSAGE)
        String contactPhone,
        @Email @Size(max = 255) String contactEmail) {

    public UpdateOutletDetailsRequest {
        name = InputText.strip(name);
        description = InputText.strip(description);
        location = InputText.strip(location);
        contactPhone = InputText.strip(contactPhone);
        contactEmail = InputText.strip(contactEmail);
    }
}
