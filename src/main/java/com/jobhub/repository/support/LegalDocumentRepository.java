package com.jobhub.repository.support;

import com.jobhub.entity.support.LegalDocument;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;

public interface LegalDocumentRepository extends JpaRepository<LegalDocument, Long> {
    /** PUBLISHED versions already in effect that could apply to this audience, market and languages. */
    @Query("""
            select d from LegalDocument d
            where d.status = 'PUBLISHED' and d.effectiveDate <= :today and d.audience in :audiences
              and d.language in :languages and (d.marketId is null or d.marketId = :marketId)
            """)
    List<LegalDocument> findEffective(@Param("today") LocalDate today, @Param("audiences") Collection<String> audiences,
                                      @Param("languages") Collection<String> languages, @Param("marketId") Long marketId);

    boolean existsByTypeAndAudienceAndLanguageAndVersionAndStatusIn(String type, String audience, String language,
                                                                     String version, Collection<String> statuses);

    @Query("""
            select d from LegalDocument d
            where (:type is null or d.type = :type) and (:status is null or d.status = :status)
              and (:marketId is null or d.marketId = :marketId)
            order by d.documentId desc
            """)
    Page<LegalDocument> search(@Param("type") String type, @Param("status") String status,
                               @Param("marketId") Long marketId, Pageable page);
}
