package com.newbank.microservices.genai.dto;

import java.util.Date;

import com.fasterxml.jackson.annotation.JsonFormat;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** #3: constraints are enforced with @Valid at the tool/controller boundary. */
public record AccountRequest(
        int id,
        @JsonFormat(pattern = "yyyy-MM-dd") @NotNull Date birthDate,
        @NotBlank @Size(max = 100) String name,
        @Min(1) @Max(5) int typeId) {
}
