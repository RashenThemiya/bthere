package com.jobhub.service.market;

import com.jobhub.dto.market.HospitalApi.*;
import com.jobhub.entity.market.Hospital;
import com.jobhub.exception.ConflictException;
import com.jobhub.exception.ResourceNotFoundException;
import com.jobhub.repository.market.HospitalRepository;
import com.jobhub.repository.market.MarketRepository;
import com.jobhub.service.audit.AuditService;
import com.jobhub.service.finance.BankCatalogService;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;

/**
 * Admin-managed hospital directory. Customers pick a district (or drop a map pin, or search all of the market) and the
 * app stores the chosen hospital's name in the booking field and its coordinates as the meeting point.
 */
@Service @RequiredArgsConstructor
public class HospitalService {
    static final int MAX_PAGE = 200, MAX_IMPORT_ROWS = 5000, MAX_ERRORS = 50;
    static final double MAX_RADIUS_KM = 100;
    private static final List<String> COLUMNS = List.of("name", "district", "latitude", "longitude", "sector", "category", "city", "sourceRef");

    private final HospitalRepository hospitals;
    private final MarketRepository markets;
    private final AuditService audit;

    // ---------- customer ----------

    @Transactional(readOnly = true)
    public List<District> districts(Long marketId) {
        return hospitals.districtCounts(requireMarket(marketId)).stream()
                .map(r -> new District((String) r[0], ((Number) r[1]).longValue())).toList();
    }

    /** Active hospitals: by district and/or name; with lat+lng, nearest first within radiusKm (default 10). */
    @Transactional(readOnly = true)
    public Page<View> search(Long marketId, String district, String q, BigDecimal lat, BigDecimal lng, Double radiusKm,
                             int page, int size) {
        requireMarket(marketId);
        pageCheck(page, size);
        if ((lat == null) != (lng == null)) throw new IllegalArgumentException("Send both lat and lng, or neither");
        if (lat == null) return hospitals.search(marketId, Hospital.ACTIVE, lower(district), like(q), PageRequest.of(page, size))
                .map(h -> view(h, null));
        double radius = radiusKm == null ? 10 : radiusKm;
        if (radius <= 0 || radius > MAX_RADIUS_KM) throw new IllegalArgumentException("radiusKm must be above 0 and at most " + (int) MAX_RADIUS_KM);
        double dLat = radius / 111.0, dLng = radius / (111.0 * Math.max(0.1, Math.cos(Math.toRadians(lat.doubleValue()))));
        String d = lower(district);
        List<View> found = hospitals.within(marketId, bd(lat.doubleValue() - dLat), bd(lat.doubleValue() + dLat),
                        bd(lng.doubleValue() - dLng), bd(lng.doubleValue() + dLng), like(q)).stream()
                .filter(h -> d == null || h.getDistrict().toLowerCase(Locale.ROOT).equals(d))
                .map(h -> view(h, km(lat, lng, h.getLatitude(), h.getLongitude())))
                .filter(v -> v.distanceKm() <= radius)
                .sorted(Comparator.comparing(View::distanceKm).thenComparing(View::name)).toList();
        int from = Math.min(page * size, found.size());
        return new org.springframework.data.domain.PageImpl<>(found.subList(from, Math.min(from + size, found.size())),
                PageRequest.of(page, size), found.size());
    }

    // ---------- admin ----------

    @Transactional(readOnly = true)
    public Page<View> adminList(Long marketId, String district, String q, String status, int page, int size) {
        requireMarket(marketId);
        pageCheck(page, size);
        String s = status == null || status.isBlank() ? null : status.trim().toUpperCase(Locale.ROOT);
        if (s != null && !Set.of(Hospital.ACTIVE, Hospital.INACTIVE).contains(s))
            throw new IllegalArgumentException("status must be ACTIVE or INACTIVE");
        return hospitals.search(marketId, s, lower(district), like(q), PageRequest.of(page, size)).map(h -> view(h, null));
    }

    @Transactional
    public View create(Long adminId, Upsert in) {
        requireMarket(in.marketId());
        var h = new Hospital();
        apply(h, in);
        unique(h);
        h = hospitals.save(h);
        audit.record(adminId, "HOSPITAL_CREATED", "HOSPITAL", h.getHospitalId(), null, snapshot(h));
        return view(h, null);
    }

    @Transactional
    public View update(Long adminId, Long hospitalId, Upsert in) {
        var h = find(hospitalId);
        requireMarket(in.marketId());
        var before = snapshot(h);
        apply(h, in);
        unique(h);
        h = hospitals.save(h);
        audit.record(adminId, "HOSPITAL_UPDATED", "HOSPITAL", hospitalId, before, snapshot(h));
        return view(h, null);
    }

    @Transactional
    public View status(Long adminId, Long hospitalId, String status) {
        var h = find(hospitalId);
        String before = h.getStatus();
        h.setStatus(status);
        audit.record(adminId, "HOSPITAL_STATUS_CHANGED", "HOSPITAL", hospitalId, Map.of("status", before), Map.of("status", status));
        return view(hospitals.save(h), null);
    }

    /**
     * CSV header: name,district,latitude,longitude,sector,category,city,sourceRef (any order; name, district,
     * latitude, longitude, sector required). A row matches an existing hospital by sourceRef, else by district + name;
     * matches are updated, others created. Bad rows are reported and skipped; nothing is deleted.
     */
    @Transactional
    public ImportResult importCsv(Long adminId, Long marketId, String csv) {
        requireMarket(marketId);
        if (csv == null || csv.isBlank()) throw new IllegalArgumentException("CSV body is required");
        String[] lines = csv.replace("\uFEFF", "").split("\\r?\\n");
        List<String> header = BankCatalogService.parseCsvLine(lines[0]).stream().map(String::trim).toList();
        Map<String, Integer> col = new HashMap<>();
        for (int i = 0; i < header.size(); i++) col.put(header.get(i), i);
        for (String needed : List.of("name", "district", "latitude", "longitude", "sector"))
            if (!col.containsKey(needed)) throw new IllegalArgumentException("CSV header must include " + String.join(",", COLUMNS));
        if (lines.length - 1 > MAX_IMPORT_ROWS) throw new IllegalArgumentException("At most " + MAX_IMPORT_ROWS + " rows per import");
        int rows = 0, created = 0, updated = 0, unchanged = 0, rejected = 0;
        List<String> errors = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (int i = 1; i < lines.length; i++) {
            if (lines[i].isBlank()) continue;
            rows++;
            List<String> cells = BankCatalogService.parseCsvLine(lines[i]);
            try {
                Upsert in = new Upsert(marketId, cell(cells, col, "name"), cell(cells, col, "district"), cell(cells, col, "city"),
                        sector(cell(cells, col, "sector")), cell(cells, col, "category"),
                        number(cell(cells, col, "latitude"), "latitude"), number(cell(cells, col, "longitude"), "longitude"),
                        cell(cells, col, "sourceRef"));
                validate(in);
                String key = in.district().toLowerCase(Locale.ROOT) + "|" + in.name().toLowerCase(Locale.ROOT);
                if (!seen.add(key)) throw new IllegalArgumentException("same name twice in " + in.district());
                var existing = (in.sourceRef() == null ? Optional.<Hospital>empty() : hospitals.findByMarketIdAndSourceRef(marketId, in.sourceRef()))
                        .or(() -> hospitals.findByMarketIdAndDistrictIgnoreCaseAndNameIgnoreCase(marketId, in.district(), in.name()));
                if (existing.isPresent()) {
                    var h = existing.get();
                    var before = snapshot(h);
                    apply(h, in);
                    if (before.equals(snapshot(h))) { unchanged++; continue; }
                    hospitals.save(h); updated++;
                } else {
                    var h = new Hospital(); apply(h, in); hospitals.save(h); created++;
                }
            } catch (IllegalArgumentException e) {
                rejected++;
                if (errors.size() < MAX_ERRORS) errors.add("Line " + (i + 1) + ": " + e.getMessage());
            }
        }
        audit.record(adminId, "HOSPITALS_IMPORTED", "MARKET", marketId, null,
                Map.of("rows", rows, "created", created, "updated", updated, "unchanged", unchanged, "rejected", rejected));
        return new ImportResult(rows, created, updated, unchanged, rejected, errors);
    }

    // ---------- helpers ----------

    private void apply(Hospital h, Upsert in) {
        validate(in);
        h.setMarketId(in.marketId());
        h.setName(clean(in.name()));
        h.setDistrict(clean(in.district()));
        h.setCity(blankToNull(in.city()));
        h.setSector(in.sector());
        h.setCategory(blankToNull(in.category()));
        h.setLatitude(in.latitude().setScale(7, RoundingMode.HALF_UP));
        h.setLongitude(in.longitude().setScale(7, RoundingMode.HALF_UP));
        h.setSourceRef(blankToNull(in.sourceRef()));
    }

    private static void validate(Upsert in) {
        if (in.name() == null || in.name().isBlank() || in.name().trim().length() > 200) throw new IllegalArgumentException("name is required, at most 200 characters");
        if (in.district() == null || in.district().isBlank() || in.district().trim().length() > 60) throw new IllegalArgumentException("district is required, at most 60 characters");
        if (!Set.of(Hospital.GOVERNMENT, Hospital.PRIVATE).contains(in.sector())) throw new IllegalArgumentException("sector must be GOVERNMENT or PRIVATE");
        if (in.latitude() == null || in.longitude() == null) throw new IllegalArgumentException("latitude and longitude are required");
        if (in.latitude().abs().compareTo(BigDecimal.valueOf(90)) > 0 || in.longitude().abs().compareTo(BigDecimal.valueOf(180)) > 0)
            throw new IllegalArgumentException("latitude or longitude is out of range");
        if (in.city() != null && in.city().length() > 100 || in.category() != null && in.category().length() > 100
                || in.sourceRef() != null && in.sourceRef().length() > 100) throw new IllegalArgumentException("city, category and sourceRef are at most 100 characters");
    }

    private void unique(Hospital h) {
        hospitals.findByMarketIdAndDistrictIgnoreCaseAndNameIgnoreCase(h.getMarketId(), h.getDistrict(), h.getName())
                .filter(o -> !o.getHospitalId().equals(h.getHospitalId()))
                .ifPresent(o -> { throw new ConflictException("A hospital with this name already exists in " + h.getDistrict(), "HOSPITAL_DUPLICATE"); });
        if (h.getSourceRef() != null) hospitals.findByMarketIdAndSourceRef(h.getMarketId(), h.getSourceRef())
                .filter(o -> !o.getHospitalId().equals(h.getHospitalId()))
                .ifPresent(o -> { throw new ConflictException("sourceRef is already used by another hospital", "HOSPITAL_DUPLICATE"); });
    }

    private Hospital find(Long id) {
        return hospitals.findById(id).orElseThrow(() -> new ResourceNotFoundException("Hospital not found", "HOSPITAL_NOT_FOUND"));
    }

    private Long requireMarket(Long marketId) {
        if (marketId == null || markets.findById(marketId).isEmpty()) throw new ResourceNotFoundException("Market not found");
        return marketId;
    }

    private static void pageCheck(int page, int size) {
        if (page < 0 || size < 1 || size > MAX_PAGE) throw new IllegalArgumentException("page >= 0 and size 1-" + MAX_PAGE + " are required");
    }

    private static Map<String, Object> snapshot(Hospital h) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", h.getName()); m.put("district", h.getDistrict()); m.put("city", h.getCity());
        m.put("sector", h.getSector()); m.put("category", h.getCategory());
        m.put("latitude", h.getLatitude() == null ? null : h.getLatitude().toPlainString());
        m.put("longitude", h.getLongitude() == null ? null : h.getLongitude().toPlainString());
        m.put("status", h.getStatus()); m.put("sourceRef", h.getSourceRef());
        return m;
    }

    static View view(Hospital h, Double distanceKm) {
        return new View(h.getHospitalId(), h.getMarketId(), h.getName(), h.getDistrict(), h.getCity(), h.getSector(),
                h.getCategory(), h.getLatitude(), h.getLongitude(), h.getStatus(), distanceKm);
    }

    static double km(BigDecimal lat1, BigDecimal lng1, BigDecimal lat2, BigDecimal lng2) {
        double p1 = Math.toRadians(lat1.doubleValue()), p2 = Math.toRadians(lat2.doubleValue());
        double dp = p2 - p1, dl = Math.toRadians(lng2.doubleValue() - lng1.doubleValue());
        double a = Math.sin(dp / 2) * Math.sin(dp / 2) + Math.cos(p1) * Math.cos(p2) * Math.sin(dl / 2) * Math.sin(dl / 2);
        return Math.round(6371.0 * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a)) * 10.0) / 10.0;
    }

    private static String cell(List<String> cells, Map<String, Integer> col, String name) {
        Integer i = col.get(name);
        return i == null || i >= cells.size() ? null : blankToNull(cells.get(i));
    }

    private static BigDecimal number(String v, String field) {
        if (v == null) throw new IllegalArgumentException(field + " is required");
        try { return new BigDecimal(v.trim()); } catch (NumberFormatException e) { throw new IllegalArgumentException(field + " is not a number"); }
    }

    private static String sector(String v) {
        if (v == null) return null;
        String s = v.trim().toUpperCase(Locale.ROOT);
        if (s.startsWith("GOV")) return Hospital.GOVERNMENT;
        if (s.startsWith("PRIV")) return Hospital.PRIVATE;
        return s;
    }

    private static BigDecimal bd(double v) { return BigDecimal.valueOf(v); }
    private static String clean(String v) { return v.trim().replaceAll("\\s+", " "); }
    private static String blankToNull(String v) { return v == null || v.isBlank() ? null : v.trim(); }
    private static String lower(String v) { return v == null || v.isBlank() ? null : v.trim().toLowerCase(Locale.ROOT); }
    private static String like(String v) {
        if (v == null || v.isBlank()) return null;
        String s = v.trim().toLowerCase(Locale.ROOT).replace("\\", "").replace("%", "").replace("_", "");
        return s.isEmpty() ? null : "%" + s + "%";
    }
}
