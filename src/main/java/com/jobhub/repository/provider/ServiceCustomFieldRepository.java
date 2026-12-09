package com.jobhub.repository.provider;

import com.jobhub.entity.provider.ServiceCustomField;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface ServiceCustomFieldRepository extends JpaRepository<ServiceCustomField, Long> {
    @org.springframework.data.jpa.repository.Query("select distinct f from ServiceCustomField f left join f.optionIds ids where f.optionId = :optionId or ids = :optionId")
    List<ServiceCustomField> findSharedForOption(@org.springframework.data.repository.query.Param("optionId") Long optionId);
    List<ServiceCustomField> findAllByServiceProviderTypeIdOrderByDisplayOrderAscLabelAsc(Long typeId);
    List<ServiceCustomField> findAllByServiceProviderTypeIdAndScopeAndStatusOrderByDisplayOrderAscLabelAsc(
            Long typeId, String scope, String status);
    List<ServiceCustomField> findAllByFieldIdIn(Collection<Long> ids);
    Optional<ServiceCustomField> findByFieldIdAndServiceProviderTypeId(Long fieldId, Long typeId);
    boolean existsByServiceProviderTypeIdAndScopeAndOptionIdAndCodeIgnoreCase(
            Long typeId, String scope, Long optionId, String code);
    long countByScopeAndStatus(String scope, String status);
    /** Active and inactive fields of the given services plus every field linked to the given options, with option links loaded. */
    @org.springframework.data.jpa.repository.Query("""
            select distinct f from ServiceCustomField f left join fetch f.optionIds
            where f.serviceProviderTypeId in :typeIds or f.optionId in :optionIds
               or f.fieldId in (select g.fieldId from ServiceCustomField g join g.optionIds i where i in :optionIds)
            """)
    java.util.List<com.jobhub.entity.provider.ServiceCustomField> findForCompletion(@org.springframework.data.repository.query.Param("typeIds") java.util.Collection<Long> typeIds, @org.springframework.data.repository.query.Param("optionIds") java.util.Collection<Long> optionIds);
    @org.springframework.data.jpa.repository.Query("select f.fieldId from ServiceCustomField f where f.fieldId in :ids and f.valueSource = 'PROVIDER_PROFILE'")
    java.util.List<Long> findProfileBackedIds(@org.springframework.data.repository.query.Param("ids") java.util.Collection<Long> fieldIds);
}
