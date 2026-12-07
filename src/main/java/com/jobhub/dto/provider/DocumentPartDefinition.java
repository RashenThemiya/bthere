package com.jobhub.dto.provider;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.constraints.*;
import java.util.List;

public record DocumentPartDefinition(
        @NotBlank @Pattern(regexp="[A-Z][A-Z0-9_]{0,49}") String code,
        @NotBlank @Size(max=150) String label,
        boolean required,
        @Min(1) @Max(100) int maximumFiles,
        @Min(1) @Max(100) int maximumFileSizeMb,
        @NotEmpty List<@NotBlank String> allowedFileTypes,
        /* Optional per-part capture guide; overrides the document type's. Left out of stored JSON when null. */
        @JsonInclude(JsonInclude.Include.NON_NULL) DocumentCaptureConfig captureConfig
) {
    public DocumentPartDefinition(String code, String label, boolean required, int maximumFiles,
                                  int maximumFileSizeMb, List<String> allowedFileTypes) {
        this(code, label, required, maximumFiles, maximumFileSizeMb, allowedFileTypes, null);
    }

    public DocumentPartDefinition withCaptureConfig(DocumentCaptureConfig value) {
        return new DocumentPartDefinition(code, label, required, maximumFiles, maximumFileSizeMb, allowedFileTypes, value);
    }
}
