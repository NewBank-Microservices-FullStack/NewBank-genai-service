package com.newbank.microservices.genai.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** #11: JSON contract — replaces raw String in/out on POST /chatclient. */
public record ChatRequest(
        @NotBlank @Size(max = 4000) String message,
        @Size(max = 128) @Pattern(regexp = "^$|^[A-Za-z0-9._:-]+$", message = "must contain safe identifier characters") String conversationId,
        @Size(max = 128) @Pattern(regexp = "^$|^[A-Za-z0-9._:-]+$", message = "must contain safe identifier characters") String sessionId,
        /** #3: write tools only run when the user explicitly confirms (defaults to false if omitted). */
        Boolean confirmWrites) {

    public boolean isConfirmWrites() {
        return Boolean.TRUE.equals(confirmWrites);
    }
}
