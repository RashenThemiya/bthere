package com.jobhub.entity.support;

import com.jobhub.entity.AuditedEntity;
import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** One FAQ entry. marketId null = every market; audience ALL, CUSTOMER or SERVICE_PROVIDER. */
@Entity
@Table(name = "help_faq", indexes = @Index(name = "idx_help_faq_lookup", columnList = "status, language, market_id"))
@Getter
@Setter
@NoArgsConstructor
public class HelpFaq extends AuditedEntity {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long faqId;
    private Long marketId;
    @Column(nullable = false, length = 8)
    private String language;
    @Column(nullable = false, length = 20)
    private String audience;
    @Column(length = 50)
    private String category;
    @Column(nullable = false, length = 300)
    private String question;
    @Column(nullable = false, columnDefinition = "TEXT")
    private String answer;
    private int sortOrder;
    @Column(nullable = false, length = 20)
    private String status;
}
