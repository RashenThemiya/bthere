package com.jobhub.dto.provider;

import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;

import java.util.List;

public record ProviderCustomSubmissionRequest(
        @NotNull List<@Valid Entry> submissions
) {
    /**
     * action: SET (default) stores value; RESUBMIT sends an identical rejected answer back to review; OVERRIDE stores
     * this registration's own answer even when it equals the reused one; CLEAR removes this registration's own answer
     * and must not carry a value. An identical SET is a no-op.
     */
    public record Entry(@NotNull Long fieldId, JsonNode value, String action) {
        public Entry(Long fieldId, JsonNode value) { this(fieldId, value, null); }
    }
}
