package com.campusfoodcourt.campus_foodcourt.vendors.dto;

import com.campusfoodcourt.campus_foodcourt.validation.ContactPatterns;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/**
 * Proposed outlet details of a vendor application. Only these fields are accepted: the applicant, status, reviewer
 * and any ids are never taken from the client. Length limits match the outlets columns, so an approved application
 * always fits into an outlet. Values are trimmed by the service; optional blank values are stored as NULL.
 * Operating hours are not part of an application; the vendor sets them after approval.
 */
public record VendorApplicationRequest(
        @NotBlank @Size(max = 100) String proposedName,
        @Size(max = 1000) String proposedDescription,
        @NotBlank @Size(max = 200) String proposedLocation,
        @Size(max = 20) @Pattern(regexp = ContactPatterns.PHONE, message = ContactPatterns.PHONE_MESSAGE)
        String proposedContactPhone,
        @Email @Size(max = 255) String proposedContactEmail) {
}
