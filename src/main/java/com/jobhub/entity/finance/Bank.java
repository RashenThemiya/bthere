package com.jobhub.entity.finance;

import com.jobhub.entity.AuditedEntity;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** Admin-managed payout bank. Only ACTIVE banks are offered to users. code is the national bank code (LK: 4 digits). */
@Entity @Getter @Setter @NoArgsConstructor
@Table(name = "bank", uniqueConstraints = @UniqueConstraint(name = "uk_bank_country_code", columnNames = {"country_code", "code"}))
public class Bank extends AuditedEntity {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long bankId;
    @Column(length = 2, nullable = false)
    private String countryCode;
    @Column(length = 20, nullable = false)
    private String code;
    /** Bank-level SWIFT/BIC (8 or 11); branches can have their own. */
    @Column(length = 11)
    private String swiftCode;
    @Column(length = 100, nullable = false)
    private String name;
    @Column(length = 20, nullable = false)
    private String status;
    @Column(nullable = false, columnDefinition = "boolean default true")
    private boolean branchRequired = true;
    @Column(nullable = false)
    private Integer accountNumberMinLength;
    @Column(nullable = false)
    private Integer accountNumberMaxLength;
    private Integer displayOrder;
}
