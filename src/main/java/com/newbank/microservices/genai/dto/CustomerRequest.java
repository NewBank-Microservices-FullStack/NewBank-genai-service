package com.newbank.microservices.genai.dto;

import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** #3: constraints are enforced with @Valid at the tool/controller boundary. */
public record CustomerRequest(
        @NotBlank @Size(max = 80) String firstName,
        @NotBlank @Size(max = 80) String lastName,
        @NotBlank @Size(max = 200) String address,
        @NotBlank @Size(max = 80) String city,
        @NotBlank @Digits(fraction = 0, integer = 12) String telephone) {
}
