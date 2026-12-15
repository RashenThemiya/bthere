package com.jobhub.repository.provider;
import com.jobhub.entity.provider.ProviderEvidenceRevision;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.*;
public interface ProviderEvidenceRevisionRepository extends JpaRepository<ProviderEvidenceRevision,String> {
    Optional<ProviderEvidenceRevision> findByUserIdAndIdempotencyKey(Long userId,String key);
    List<ProviderEvidenceRevision> findAllByUserIdAndKindAndTargetIdOrderBySubmittedAtAsc(Long userId,String kind,Long targetId);
    boolean existsByKindAndTargetIdAndState(String kind,Long targetId,String state);
    org.springframework.data.domain.Page<ProviderEvidenceRevision> findAllByState(String state,org.springframework.data.domain.Pageable page);
}
