package com.jobhub.entity.finance;

import com.jobhub.entity.AuditedEntity;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** Admin-managed branch of a {@link Bank}. code is the bank's branch code (LK: 3 digits). */
@Entity @Getter @Setter @NoArgsConstructor
@Table(name = "bank_branch", uniqueConstraints = @UniqueConstraint(name = "uk_bank_branch_code", columnNames = {"bank_id", "code"}))
public class BankBranch extends AuditedEntity {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long branchId;
    @Column(nullable = false)
    private Long bankId;
    @Column(length = 20, nullable = false)
    private String code;
    @Column(length = 150, nullable = false)
    private String name;
    @Column(length = 100)
    private String city;
    /** SWIFT/BIC, 8 or 11 characters; null when the branch has none. */
    @Column(length = 11)
    private String swiftCode;
    @Column(length = 20, nullable = false)
    private String status;
}
