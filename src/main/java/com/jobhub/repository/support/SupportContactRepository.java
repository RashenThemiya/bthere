package com.jobhub.repository.support;

import com.jobhub.entity.support.SupportContact;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;

public interface SupportContactRepository extends JpaRepository<SupportContact, Long> {
    /** ACTIVE channels for these audiences, for the market or every market, in this language or any language. */
    @Query("""
            select c from SupportContact c
            where c.status = 'ACTIVE' and c.audience in :audiences
              and (c.marketId is null or c.marketId = :marketId)
              and (c.language is null or c.language = :language)
            order by c.sortOrder asc, c.contactId asc
            """)
    List<SupportContact> findVisible(@Param("language") String language, @Param("audiences") Collection<String> audiences,
                                     @Param("marketId") Long marketId);

    @Query("""
            select c from SupportContact c
            where (:marketId is null or c.marketId = :marketId) and (:status is null or c.status = :status)
            order by c.contactId desc
            """)
    List<SupportContact> search(@Param("marketId") Long marketId, @Param("status") String status);
}
