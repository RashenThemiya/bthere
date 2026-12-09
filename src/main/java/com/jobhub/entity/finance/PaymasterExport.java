package com.jobhub.entity.finance;

import com.jobhub.entity.CreatedEntity;
import jakarta.persistence.*;
import lombok.*;
import java.math.BigDecimal;

/** One Paymaster generate: the selected withdrawals, split into files of at most maxFileAmount. Values are copies. */
@Entity @Getter @Setter @NoArgsConstructor
@Table(name = "paymaster_export")
public class PaymasterExport extends CreatedEntity {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) private Long exportId;
    @Column(nullable = false, length = 40) private String formatCode;
    @Column(nullable = false, length = 3, columnDefinition = "char(3)") private String currencyCode;
    @Column(nullable = false, precision = 19, scale = 2) private BigDecimal maxFileAmount;
    @Column(nullable = false, length = 30) private String senderDescription;
    @Column(nullable = false, length = 30) private String beneficiaryDescription;
    @Column(nullable = false, length = 6) private String purposeCode;
    @Column(nullable = false, length = 150) private String purposeDescription;
    @Column(nullable = false, precision = 19, scale = 2) private BigDecimal totalAmount;
    @Column(nullable = false) private Integer withdrawalCount;
    @Column(nullable = false) private Integer fileCount;
    @Column(nullable = false) private Long generatedByUserId;
}
