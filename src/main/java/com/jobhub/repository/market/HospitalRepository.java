package com.jobhub.repository.market;

import com.jobhub.entity.market.Hospital;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

public interface HospitalRepository extends JpaRepository<Hospital, Long> {
    /** status null = any; district null = all districts; q null = no name filter (q is lower-case, already wrapped in %). */
    @Query("""
            select h from Hospital h where h.marketId = :marketId
              and (:status is null or h.status = :status)
              and (:district is null or lower(h.district) = :district)
              and (:q is null or lower(h.name) like :q)
            order by h.district asc, h.name asc""")
    Page<Hospital> search(@Param("marketId") Long marketId, @Param("status") String status,
                          @Param("district") String district, @Param("q") String q, Pageable page);

    /** Bounding-box pre-filter for nearby search; exact distance is computed in the service. */
    @Query("""
            select h from Hospital h where h.marketId = :marketId and h.status = 'ACTIVE'
              and h.latitude between :minLat and :maxLat and h.longitude between :minLng and :maxLng
              and (:q is null or lower(h.name) like :q)""")
    List<Hospital> within(@Param("marketId") Long marketId, @Param("minLat") BigDecimal minLat, @Param("maxLat") BigDecimal maxLat,
                          @Param("minLng") BigDecimal minLng, @Param("maxLng") BigDecimal maxLng, @Param("q") String q);

    @Query("select h.district, count(h) from Hospital h where h.marketId = :marketId and h.status = 'ACTIVE' group by h.district order by h.district")
    List<Object[]> districtCounts(@Param("marketId") Long marketId);

    Optional<Hospital> findByMarketIdAndSourceRef(Long marketId, String sourceRef);
    Optional<Hospital> findByMarketIdAndDistrictIgnoreCaseAndNameIgnoreCase(Long marketId, String district, String name);
}
