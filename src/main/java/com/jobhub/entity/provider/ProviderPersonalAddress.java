package com.jobhub.entity.provider;

import com.jobhub.entity.AuditedEntity;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;

/**
 * A provider's own home/personal address, shown on Personal Information. One row per provider; clearing the
 * address deletes the row. Nothing in matching, coverage, service areas or market assignment reads this table.
 */
@Entity
@Table(name = "provider_personal_address")
@Getter
@Setter
@NoArgsConstructor
public class ProviderPersonalAddress extends AuditedEntity {

    @Id
    private Long serviceProviderId;
    @Column(nullable = false)
    private String addressLine1;
    private String addressLine2;
    @Column(nullable = false, length = 100)
    private String city;
    @Column(length = 100)
    private String district;
    @Column(length = 100)
    private String province;
    @Column(length = 20)
    private String postalCode;
    @Column(length = 2)
    private String countryCode;
    @Column(precision = 9, scale = 6)
    private BigDecimal latitude;
    @Column(precision = 9, scale = 6)
    private BigDecimal longitude;
}
