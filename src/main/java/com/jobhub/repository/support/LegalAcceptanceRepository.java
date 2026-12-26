package com.jobhub.repository.support;

import com.jobhub.entity.support.LegalAcceptance;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;

public interface LegalAcceptanceRepository extends JpaRepository<LegalAcceptance, Long> {
    List<LegalAcceptance> findByUserIdAndDocumentIdIn(Long userId, Collection<Long> documentIds);
}
