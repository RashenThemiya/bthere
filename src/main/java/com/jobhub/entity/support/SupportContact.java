package com.jobhub.entity.support;

import com.jobhub.entity.AuditedEntity;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** A support channel shown on Help & Support. marketId / language null = applies to all. */
@Entity
@Table(name = "support_contact")
@Getter
@Setter
@NoArgsConstructor
public class SupportContact extends AuditedEntity {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long contactId;
    private Long marketId;
    @Column(length = 8)
    private String language;
    @Column(nullable = false, length = 20)
    private String audience;
    /** PHONE, EMAIL, WHATSAPP or WEBSITE. */
    @Column(nullable = false, length = 20)
    private String channel;
    @Column(nullable = false, length = 100)
    private String label;
    @Column(name = "contact_value", nullable = false, length = 255)
    private String value;
    @Column(length = 200)
    private String availabilityText;
    private int sortOrder;
    @Column(nullable = false, length = 20)
    private String status;
}
