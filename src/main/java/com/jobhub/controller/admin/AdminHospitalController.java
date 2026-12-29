package com.jobhub.controller.admin;

import com.jobhub.dto.market.HospitalApi.*;
import com.jobhub.security.AuthenticatedUser;
import com.jobhub.service.market.HospitalService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

/** Hospital directory management. Every change is audited. */
@RestController @RequiredArgsConstructor
@RequestMapping("/api/v1/admin/hospitals")
@PreAuthorize("hasRole('SUPER_ADMIN')")
public class AdminHospitalController {
    private final HospitalService hospitals;

    @GetMapping
    public Page<View> list(@RequestParam Long marketId, @RequestParam(required = false) String district,
                           @RequestParam(required = false) String q, @RequestParam(required = false) String status,
                           @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "50") int size) {
        return hospitals.adminList(marketId, district, q, status, page, size);
    }

    @PostMapping
    public View create(@AuthenticationPrincipal AuthenticatedUser user, @Valid @RequestBody Upsert input) {
        return hospitals.create(user.id(), input);
    }

    @PutMapping("/{hospitalId}")
    public View update(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable Long hospitalId, @Valid @RequestBody Upsert input) {
        return hospitals.update(user.id(), hospitalId, input);
    }

    @PatchMapping("/{hospitalId}/status")
    public View status(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable Long hospitalId, @Valid @RequestBody Status input) {
        return hospitals.status(user.id(), hospitalId, input.status());
    }

    /** CSV columns: name,district,latitude,longitude,sector,category,city,sourceRef. Updates matches, never deletes. */
    @PostMapping(value = "/import", consumes = {"text/csv", "text/plain"})
    public ImportResult importCsv(@AuthenticationPrincipal AuthenticatedUser user, @RequestParam Long marketId, @RequestBody String csv) {
        return hospitals.importCsv(user.id(), marketId, csv);
    }
}
