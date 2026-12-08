package com.jobhub.entity.finance;

import com.jobhub.entity.CreatedEntity;
import jakarta.persistence.*;
import lombok.*;

/**
 * Links a user to their Genie Business customer, which holds their saved cards. One per user and funding mode,
 * because sandbox and live Genie are separate systems. Card numbers and tokens stay at Genie.
 */
@Entity @Getter @Setter @NoArgsConstructor
@Table(name = "genie_customer",
        uniqueConstraints = @UniqueConstraint(name = "uk_genie_customer_user_mode", columnNames = {"user_id", "mode"}))
public class GenieCustomer extends CreatedEntity {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) private Long genieCustomerRowId;
    @Column(name = "user_id", nullable = false) private Long userId;
    @Column(nullable = false, length = 16) private String mode;
    @Column(nullable = false, length = 64) private String genieCustomerId;
}
