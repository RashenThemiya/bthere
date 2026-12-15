package com.jobhub.dto.provider;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.List;

public final class ProviderEvidenceApi {
    private ProviderEvidenceApi() {}
    public record Change(@NotBlank @Pattern(regexp="CORRECT|REPLACE|RENEW|RESUBMIT|DELETE") String operation,
                         @NotNull JsonNode payload,String priorRevisionId) {
        @Override public String toString() { return "EvidenceChange[REDACTED]"; }
    }
    public record Decision(@NotBlank @Pattern(regexp="APPROVED|REJECTED") String status,@Size(max=1000) String note) {
        @Override public String toString() { return "EvidenceDecision[REDACTED]"; }
    }
    public record Revision(String revisionId,Long userId,Long providerId,String kind,Long targetId,String operation,String priorRevisionId,String baseRevisionId,
                           JsonNode payload,String state,String retainedState,Instant submittedAt,Long reviewedBy,Instant reviewedAt,String reviewNote) {
        @Override public String toString() { return "EvidenceRevision[REDACTED]"; }
    }
    public record History(String effectiveRevisionId,String effectiveHash,JsonNode effective,List<Revision> revisions) {
        @Override public String toString() { return "EvidenceHistory[REDACTED]"; }
    }
}
