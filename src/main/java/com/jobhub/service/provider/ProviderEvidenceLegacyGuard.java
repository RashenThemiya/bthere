package com.jobhub.service.provider;
import com.jobhub.entity.provider.*;
import com.jobhub.exception.ConflictException;
import jakarta.persistence.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

/** V2-managed targets cannot be overwritten through a legacy management or review path. */
@Component @RequiredArgsConstructor
public class ProviderEvidenceLegacyGuard {
    private final EntityManager em;
    public void requireEditable(String kind,Long id,Long providerId) {
        if(id==null) return;
        var provider=em.find(ServiceProvider.class,providerId,LockModeType.PESSIMISTIC_WRITE);
        if(provider!=null) em.refresh(provider,LockModeType.PESSIMISTIC_WRITE);
        if(em.find(ProviderEvidenceHead.class,kind+":"+id,LockModeType.PESSIMISTIC_READ)!=null)
            throw new ConflictException("This evidence is managed by reviewed revisions; use the v2 evidence revision endpoints","EVIDENCE_REVIEW_REQUIRED");
    }
}
