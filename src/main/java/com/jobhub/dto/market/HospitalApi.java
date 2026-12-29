package com.jobhub.dto.market;

import jakarta.validation.constraints.*;

import java.math.BigDecimal;
import java.util.List;

public final class HospitalApi {
    private HospitalApi() {}

    /** distanceKm only on nearby (lat/lng) searches. */
    public record View(Long hospitalId, Long marketId, String name, String district, String city, String sector,
                       String category, BigDecimal latitude, BigDecimal longitude, String status, Double distanceKm) {}

    public record District(String district, long hospitalCount) {}

    public record Upsert(@NotNull Long marketId,
                         @NotBlank @Size(max = 200) String name,
                         @NotBlank @Size(max = 60) String district,
                         @Size(max = 100) String city,
                         @NotBlank @Pattern(regexp = "GOVERNMENT|PRIVATE") String sector,
                         @Size(max = 100) String category,
                         @NotNull @DecimalMin("-90") @DecimalMax("90") BigDecimal latitude,
                         @NotNull @DecimalMin("-180") @DecimalMax("180") BigDecimal longitude,
                         @Size(max = 100) String sourceRef) {}

    public record Status(@NotBlank @Pattern(regexp = "ACTIVE|INACTIVE") String status) {}

    public record ImportResult(int rows, int created, int updated, int unchanged, int rejected, List<String> errors) {}
}
