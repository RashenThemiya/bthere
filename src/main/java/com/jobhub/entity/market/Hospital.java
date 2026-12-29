package com.jobhub.entity.market;

import com.jobhub.entity.CreatedEntity;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.UpdateTimestamp;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** A hospital customers can pick for a booking (see HospitalService). Admin-managed; never hard-coded. */
@Entity @Getter @Setter @NoArgsConstructor
@Table(name = "hospital_directory",
        uniqueConstraints = {
                @UniqueConstraint(name = "uk_hospital_dir_market_district_name", columnNames = {"market_id", "district", "name"}),
                @UniqueConstraint(name = "uk_hospital_dir_market_source", columnNames = {"market_id", "source_ref"})},
        indexes = @Index(name = "idx_hospital_dir_market_status_district", columnList = "market_id,status,district"))
public class Hospital extends CreatedEntity {
    public static final String ACTIVE = "ACTIVE", INACTIVE = "INACTIVE", GOVERNMENT = "GOVERNMENT", PRIVATE = "PRIVATE";

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) private Long hospitalId;
    @Column(name = "market_id", nullable = false) private Long marketId;
    @Column(nullable = false, length = 200) private String name;
    @Column(nullable = false, length = 60) private String district;
    @Column(length = 100) private String city;
    @Column(nullable = false, length = 20) private String sector;
    @Column(length = 100) private String category;
    @Column(nullable = false, precision = 10, scale = 7) private BigDecimal latitude;
    @Column(nullable = false, precision = 10, scale = 7) private BigDecimal longitude;
    @Column(nullable = false, length = 20) private String status = ACTIVE;
    @Column(name = "source_ref", length = 100) private String sourceRef;
    @UpdateTimestamp private LocalDateTime updatedAt;
}
