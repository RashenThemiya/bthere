package com.jobhub.repository.support;

import com.jobhub.entity.support.HelpFaq;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;

public interface HelpFaqRepository extends JpaRepository<HelpFaq, Long> {
    /** ACTIVE entries for this language, for the market or every market, for these audiences. */
    @Query("""
            select f from HelpFaq f
            where f.status = 'ACTIVE' and f.language = :language and f.audience in :audiences
              and (f.marketId is null or f.marketId = :marketId)
            order by f.sortOrder asc, f.faqId asc
            """)
    List<HelpFaq> findVisible(@Param("language") String language, @Param("audiences") Collection<String> audiences,
                              @Param("marketId") Long marketId);

    @Query("""
            select f from HelpFaq f
            where (:marketId is null or f.marketId = :marketId) and (:language is null or f.language = :language)
              and (:audience is null or f.audience = :audience) and (:status is null or f.status = :status)
            order by f.faqId desc
            """)
    Page<HelpFaq> search(@Param("marketId") Long marketId, @Param("language") String language,
                         @Param("audience") String audience, @Param("status") String status, Pageable page);
}
