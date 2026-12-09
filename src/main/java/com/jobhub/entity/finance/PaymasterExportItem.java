package com.jobhub.entity.finance;

import jakarta.persistence.*;
import lombok.*;
import java.math.BigDecimal;

/** One line of a Paymaster file. Only the account's last 4 digits are kept here; the full number is in the file. */
@Entity @Getter @Setter @NoArgsConstructor
@Table(name = "paymaster_export_item")
public class PaymasterExportItem {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) private Long itemId;
    @Column(nullable = false) private Long fileId;
    @Column(nullable = false) private Integer lineNumber;
    @Column(nullable = false) private Long withdrawalId;
    @Column(nullable = false) private Long userId;
    /** INTRABANK or DOMESTIC. */
    @Column(nullable = false, length = 10) private String transferType;
    @Column(nullable = false, precision = 19, scale = 2) private BigDecimal amount;
    @Column(nullable = false, length = 4) private String accountLast4;
    @Column(nullable = false, length = 100) private String accountHolderName;
    @Column(nullable = false, length = 100) private String bankName;
    @Column(length = 11) private String swiftCode;
    @Column(nullable = false, length = 30) private String reference;
}
