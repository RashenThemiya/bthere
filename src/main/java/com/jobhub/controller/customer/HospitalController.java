package com.jobhub.controller.customer;

import com.jobhub.dto.market.HospitalApi.*;
import com.jobhub.service.market.HospitalService;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.List;

/** Hospital picker for booking fields with valueSource HOSPITAL_DIRECTORY. Active hospitals only. */
@RestController @RequiredArgsConstructor
@RequestMapping("/api/v1/hospitals")
@PreAuthorize("isAuthenticated()")
public class HospitalController {
    private final HospitalService hospitals;

    @GetMapping("/districts")
    public List<District> districts(@RequestParam Long marketId) { return hospitals.districts(marketId); }

    /** district and q narrow the list; lat+lng (with radiusKm, default 10) returns nearest first with distanceKm. */
    @GetMapping
    public Page<View> search(@RequestParam Long marketId, @RequestParam(required = false) String district,
                             @RequestParam(required = false) String q, @RequestParam(required = false) BigDecimal lat,
                             @RequestParam(required = false) BigDecimal lng, @RequestParam(required = false) Double radiusKm,
                             @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "200") int size) {
        return hospitals.search(marketId, district, q, lat, lng, radiusKm, page, size);
    }
}
