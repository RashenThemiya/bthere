package com.jobhub.service.provider;

import com.fasterxml.jackson.databind.*;
import com.jobhub.dto.provider.*;
import com.jobhub.dto.provider.ProviderEvidenceApi.*;
import com.jobhub.entity.provider.*;
import com.jobhub.exception.ApiException;
import com.jobhub.repository.provider.*;
import com.jobhub.repository.account.AccountDeletionQueries;
import com.jobhub.service.upload.S3PrivateDocumentService;
import jakarta.persistence.*;
import jakarta.validation.Validator;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.domain.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.*;
import java.util.*;
import java.security.MessageDigest;
import java.nio.charset.StandardCharsets;

/** Pending evidence never mutates the legacy effective rows. Promotion and its pointer commit together. */
@Service @RequiredArgsConstructor
public class ProviderEvidenceRevisionService {
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.jobhub.service.engagement.BusinessNotices notices;
    private final EntityManager em;
    private final ObjectMapper mapper;
    private final Validator validator;
    private final ProviderProfileService profiles;
    private final ProviderEvidenceRevisionRepository revisions;
    private final DocumentPartService parts;
    private final S3PrivateDocumentService storage;
    private final ObjectProvider<ServiceCustomFieldService> fields;
    private final ProviderServiceApprovalService approvals;
    private final AccountDeletionQueries deletion;
    private final ProviderEvidenceUploadService uploads;
    private record Target(String kind,Long id,Object row,ServiceProviderTypeAssignment assignment) {}

    @Transactional
    public Revision submit(Long userId,String kind,Long targetId,String key,String expected,Change input) {
        if(key==null || !key.matches("[A-Za-z0-9_-]{8,100}")) fail(HttpStatus.BAD_REQUEST,"INVALID_IDEMPOTENCY_KEY","Use 8–100 ASCII letters, digits, underscores or hyphens");
        var provider=owner(userId,true);
        if(!"ACTIVE".equals(provider.getStatus())) fail(HttpStatus.CONFLICT,"PROVIDER_NOT_ACTIVE","Provider must be active to submit evidence");
        String requestHash=hash(mapper.valueToTree(List.of(kind,targetId,expected,input)));
        var retry=revisions.findByUserIdAndIdempotencyKey(userId,key);
        if(retry.isPresent()) {
            if(!requestHash.equals(retry.get().getPayloadHash())) fail(HttpStatus.CONFLICT,"IDEMPOTENCY_CONFLICT","Key already identifies another evidence change");
            return view(retry.get());
        }
        var target=target(provider,kind,targetId,true);
        var before=snapshot(target.row()); String current=hash(before);
        if(!current.equals(unquote(expected))) fail(HttpStatus.PRECONDITION_FAILED,"EVIDENCE_CHANGED","Reload effective evidence and review the change again");
        if(revisions.existsByKindAndTargetIdAndState(kind,targetId,"PENDING")) fail(HttpStatus.CONFLICT,"EVIDENCE_PENDING","This evidence already has a pending revision");
        if(!Set.of("CORRECT","REPLACE","RENEW","RESUBMIT","DELETE").contains(input.operation())) fail(HttpStatus.BAD_REQUEST,"INVALID_OPERATION","Unknown revision operation");
        if("RESUBMIT".equals(input.operation()) && input.priorRevisionId()==null) fail(HttpStatus.BAD_REQUEST,"PRIOR_REVISION_REQUIRED","Resubmission must reference a rejected revision");
        if(input.priorRevisionId()!=null) {
            var prior=ownedRevision(userId,input.priorRevisionId());
            if(!kind.equals(prior.getKind()) || !targetId.equals(prior.getTargetId()) || !"REJECTED".equals(prior.getState()))
                fail(HttpStatus.CONFLICT,"INVALID_PRIOR_REVISION","Correction/resubmission must reference rejected evidence for this target");
        }
        String schemaHash=hash(schema(target));
        validate(userId,target,input.operation(),input.payload());
        var head=em.find(ProviderEvidenceHead.class,kind+":"+targetId);
        if(head==null || !current.equals(head.getEffectiveHash())) {
            var baseline=row(provider,kind,targetId,"baseline-"+UUID.randomUUID(),"BASELINE",before,before,current,schemaHash,null);
            baseline.setState("BASELINE"); revisions.saveAndFlush(baseline);
            if(head==null) { head=new ProviderEvidenceHead(); head.setTargetKey(kind+":"+targetId); head.setProviderId(provider.getServiceProviderId()); em.persist(head); }
            head.setEffectiveRevisionId(baseline.getRevisionId()); head.setEffectiveHash(current);
        }
        var revision=row(provider,kind,targetId,key,input.operation(),input.payload(),before,current,schemaHash,input.priorRevisionId());
        revision.setBaseRevisionId(head.getEffectiveRevisionId());
        revision.setPayloadHash(requestHash);
        uploads.retain(userId,fileKeys(input.payload()));
        return view(revisions.saveAndFlush(revision));
    }

    @Transactional(readOnly=true)
    public History history(Long userId,String kind,Long targetId) {
        var provider=owner(userId,false);
        var head=em.find(ProviderEvidenceHead.class,kind+":"+targetId);
        JsonNode effective;
        if(head!=null && provider.getServiceProviderId().equals(head.getProviderId()) && "DELETED".equals(latestState(head))) effective=mapper.nullNode();
        else effective=snapshot(target(provider,kind,targetId,false).row());
        return new History(head==null || !hash(effective).equals(head.getEffectiveHash())?null:head.getEffectiveRevisionId(),hash(effective),effective,
                revisions.findAllByUserIdAndKindAndTargetIdOrderBySubmittedAtAsc(userId,kind,targetId).stream().map(this::view).toList());
    }
    private String latestState(ProviderEvidenceHead head) {
        return revisions.findById(head.getEffectiveRevisionId()).map(r -> "DELETE".equals(r.getOperation())?"DELETED":r.getState()).orElse("");
    }
    @Transactional(readOnly=true)
    public Revision get(Long userId,String revisionId) { return view(ownedRevision(userId,revisionId)); }
    @Transactional(readOnly=true)
    public Page<Revision> queue(String state,Pageable page) {
        if(!Set.of("PENDING","APPROVED","REJECTED").contains(state)) fail(HttpStatus.BAD_REQUEST,"INVALID_REVIEW_STATE","Invalid review state");
        return revisions.findAllByState(state,PageRequest.of(page.getPageNumber(),Math.min(page.getPageSize(),100),Sort.by("submittedAt"))).map(this::view);
    }
    @Transactional(readOnly=true)
    public Revision reviewerGet(String id) { return view(revisions.findById(id).orElseThrow(this::missing)); }

    @Transactional(isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public Revision review(Long reviewer,String id,Decision decision) {
        var hint=revisions.findById(id).orElseThrow(this::missing);
        if(reviewer.equals(hint.getUserId())) fail(HttpStatus.FORBIDDEN,"SELF_REVIEW_FORBIDDEN","You cannot review your own evidence");
        var provider=owner(hint.getUserId(),true);
        var revision=em.find(ProviderEvidenceRevision.class,id,LockModeType.PESSIMISTIC_WRITE); em.refresh(revision);
        if(!"PENDING".equals(revision.getState())) {
            if(Objects.equals(revision.getState(),decision.status()) && Objects.equals(revision.getReviewedBy(),reviewer) && Objects.equals(revision.getReviewNote(),trim(decision.note()))) return view(revision);
            fail(HttpStatus.CONFLICT,"REVISION_ALREADY_REVIEWED","Revision already has a final decision");
        }
        if(!Set.of("APPROVED","REJECTED").contains(decision.status())) fail(HttpStatus.BAD_REQUEST,"INVALID_REVIEW_STATE","Review must approve or reject");
        if("REJECTED".equals(decision.status()) && trim(decision.note())==null) fail(HttpStatus.BAD_REQUEST,"REJECTION_REASON_REQUIRED","Rejection requires a reason");
        if("APPROVED".equals(decision.status())) {
            var target=target(provider,revision.getKind(),revision.getTargetId(),true);
            if(!revision.getBaseHash().equals(hash(snapshot(target.row()))) || !revision.getSchemaHash().equals(hash(schema(target))))
                fail(HttpStatus.PRECONDITION_FAILED,"EVIDENCE_CHANGED","Effective evidence or schema changed; reject this revision and submit a fresh reviewed correction");
            // Customer tracking currently reads effective provider data. Defer promotion until existing bookings finish.
            if(deletion.activeProviderBookings(provider.getUserId())>0) fail(HttpStatus.CONFLICT,"EVIDENCE_IN_USE","Finish ongoing bookings before promoting replacement evidence");
            var payload=read(revision.getPayloadJson()); validate(provider.getUserId(),target,revision.getOperation(),payload);
            promote(target,revision,reviewer,payload);
            var head=em.find(ProviderEvidenceHead.class,revision.getKind()+":"+revision.getTargetId(),LockModeType.PESSIMISTIC_WRITE);
            head.setEffectiveRevisionId(id);
            em.flush();
            if(!"DELETE".equals(revision.getOperation())) em.refresh(target.row());
            head.setEffectiveHash(hash("DELETE".equals(revision.getOperation())?mapper.nullNode():snapshot(target.row())));
            approvals.refreshProviderApprovals(provider.getServiceProviderId());
        }
        revision.setState(decision.status()); revision.setReviewedBy(reviewer); revision.setReviewedAt(Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS)); revision.setReviewNote(trim(decision.note()));
        revisions.saveAndFlush(revision);
        if(notices!=null)notices.provider(revision.getUserId(),"EVIDENCE_REVIEW_UPDATED",revision.getKind(),revision.getTargetId(),"review:"+id,Map.of("revisionId",id,"status",decision.status()));
        return view(revision);
    }

    private ServiceProvider owner(Long userId,boolean lock) {
        var p=profiles.findByUserId(userId);
        if(lock) em.refresh(p,LockModeType.PESSIMISTIC_WRITE);
        if("DELETED".equals(p.getStatus())) fail(HttpStatus.CONFLICT,"PROVIDER_NOT_ACTIVE","Provider account has been deleted");
        return p;
    }
    private Target target(ServiceProvider provider,String kind,Long id,boolean lock) {
        Class<?> cls=switch(kind) { case "DOCUMENT" -> ServiceProviderDocument.class; case "ANSWER" -> ProviderCustomFieldSubmission.class;
            case "CERTIFICATE" -> ProviderProfessionalCertificate.class; case "EDUCATION" -> ProviderEducationQualification.class; default -> throw missing(); };
        Object value=em.find(cls,id); if(value==null) throw missing();
        if(lock) em.refresh(value,LockModeType.PESSIMISTIC_WRITE);
        if(value instanceof ServiceProviderDocument d) { if(!provider.getServiceProviderId().equals(d.getServiceProviderId())) throw missing(); return new Target(kind,id,value,null); }
        Long assignmentId=value instanceof ProviderCustomFieldSubmission a?a.getAssignmentId():value instanceof ProviderProfessionalCertificate c?c.getAssignmentId():((ProviderEducationQualification)value).getAssignmentId();
        var assignment=em.find(ServiceProviderTypeAssignment.class,assignmentId);
        if(assignment==null || !provider.getServiceProviderId().equals(assignment.getServiceProviderId())) throw missing();
        if(lock) { em.refresh(assignment,LockModeType.PESSIMISTIC_READ); RegistrationEditGuard.requireAssignmentEditable(assignment); }
        return new Target(kind,id,value,assignment);
    }
    private JsonNode schema(Target t) {
        Object definition;
        if(t.row() instanceof ServiceProviderDocument d) definition=em.find(DocumentType.class,d.getDocumentTypeId(),LockModeType.PESSIMISTIC_READ);
        else if(t.row() instanceof ProviderCustomFieldSubmission a) definition=em.find(ServiceCustomField.class,a.getFieldId(),LockModeType.PESSIMISTIC_READ);
        else definition=em.find(ServiceProviderType.class,t.assignment().getServiceProviderTypeId(),LockModeType.PESSIMISTIC_READ);
        if(definition==null) fail(HttpStatus.CONFLICT,"EVIDENCE_SCHEMA_CHANGED","Evidence schema no longer exists");
        em.refresh(definition,LockModeType.PESSIMISTIC_READ); return snapshot(definition);
    }
    private void validate(Long user,Target target,String operation,JsonNode payload) {
        if("DELETE".equals(operation)) {
            if(!payload.isObject() || !payload.isEmpty()) fail(HttpStatus.BAD_REQUEST,"INVALID_DELETE_PAYLOAD","DELETE payload must be an empty object");
            var state=snapshot(target.row()).path("verificationStatus").asText();
            if(!Set.of("CERTIFICATE","EDUCATION").contains(target.kind()) || "APPROVED".equals(state))
                fail(HttpStatus.CONFLICT,"EVIDENCE_DELETE_PROTECTED","Approved evidence and document/answer records cannot be deleted");
            var type=em.find(ServiceProviderType.class,target.assignment().getServiceProviderTypeId());
            String requirement="CERTIFICATE".equals(target.kind())?type.getCertificateRequirement():type.getEducationRequirement();
            if("REQUIRED".equals(requirement)) fail(HttpStatus.CONFLICT,"EVIDENCE_DELETE_PROTECTED","Required qualifications cannot be deleted");
            long bookings=em.createQuery("select count(j) from Job j where j.assignedServiceProviderId=:p or exists (select a.jobProviderAssignmentId from JobProviderAssignment a where a.jobId=j.jobId and a.serviceProviderId=:p)",Long.class)
                    .setParameter("p",target.assignment().getServiceProviderId()).getSingleResult();
            if(bookings>0) fail(HttpStatus.CONFLICT,"EVIDENCE_IN_USE","Historical or ongoing bookings retain this evidence");
            return;
        }
        if(payload==null || !payload.isObject()) fail(HttpStatus.BAD_REQUEST,"INVALID_EVIDENCE_PAYLOAD","Expected an object matching the target's request schema");
        if(target.row() instanceof ServiceProviderDocument d) {
            var request=body(payload,ProviderDocumentRequest.class); var type=em.find(DocumentType.class,d.getDocumentTypeId());
            if(!Objects.equals(request.documentTypeId(),d.getDocumentTypeId()) || type==null || !"ACTIVE".equals(type.getStatus())) fail(HttpStatus.BAD_REQUEST,"EVIDENCE_SCHEMA_CHANGED","Document type cannot be changed");
            parts.validateSubmission(user,type,request);
            dateMode(type.effectiveIssuedDateMode(),request.issuedDate()); dateMode(type.effectiveExpiryDateMode(),request.expiryDate());
            dates(request.issuedDate(),request.expiryDate());
        } else if(target.row() instanceof ProviderCustomFieldSubmission a) {
            if(payload.size()!=1 || !payload.has("value")) fail(HttpStatus.BAD_REQUEST,"INVALID_EVIDENCE_PAYLOAD","Answer payload must contain only value");
            fields.getObject().validateEvidenceReplacement(user,a.getSubmissionId(),payload.get("value"));
        } else if(target.row() instanceof ProviderProfessionalCertificate) {
            var r=body(payload,ProfessionalCertificateRequest.class); dates(r.issuedDate(),r.expiryDate());
            if("DISABLED".equals(em.find(ServiceProviderType.class,target.assignment().getServiceProviderTypeId()).getCertificateRequirement())) fail(HttpStatus.BAD_REQUEST,"EVIDENCE_SCHEMA_CHANGED","Certificates are disabled");
        } else {
            var r=body(payload,EducationQualificationRequest.class); dates(r.startDate(),r.completionDate());
            if("DISABLED".equals(em.find(ServiceProviderType.class,target.assignment().getServiceProviderTypeId()).getEducationRequirement())) fail(HttpStatus.BAD_REQUEST,"EVIDENCE_SCHEMA_CHANGED","Education is disabled");
        }
        var before=snapshot(target.row());
        for(String key:fileKeys(payload)) {
            storage.inspectProviderFile(user,key);
            if(!fileKeys(before).contains(key)) uploads.requireReady(user,key);
        }
        if("CORRECT".equals(operation) && !fileKeys(payload).equals(fileKeys(before))) fail(HttpStatus.BAD_REQUEST,"REPLACEMENT_REQUIRED","Use REPLACE or RENEW when changing evidence files");
        if("RENEW".equals(operation)) {
            if(target.row() instanceof ProviderCustomFieldSubmission) fail(HttpStatus.BAD_REQUEST,"INVALID_OPERATION","Dynamic answers use CORRECT, REPLACE or RESUBMIT");
            String field=target.row() instanceof ProviderEducationQualification?"completionDate":"expiryDate";
            LocalDate old=target.row() instanceof ProviderEducationQualification e?e.getCompletionDate():target.row() instanceof ProviderProfessionalCertificate c?c.getExpiryDate():((ServiceProviderDocument)target.row()).getExpiryDate();
            String next=payload.path(field).asText();
            if(next.isBlank() || next.equals("null") || old!=null && LocalDate.parse(next).compareTo(old)<=0)
                fail(HttpStatus.BAD_REQUEST,"INVALID_RENEWAL","Renewal requires a later expiry/completion date");
        }
    }
    private void promote(Target t,ProviderEvidenceRevision revision,Long reviewer,JsonNode payload) {
        if("DELETE".equals(revision.getOperation())) { em.remove(t.row()); return; }
        var now=LocalDateTime.now();
        if(t.row() instanceof ServiceProviderDocument d) {
            var r=body(payload,ProviderDocumentRequest.class); var type=em.find(DocumentType.class,d.getDocumentTypeId()); var files=parts.validateSubmission(revision.getUserId(),type,r);
            d.setDocumentName(r.documentName()==null?type.getName():r.documentName()); d.setDocumentNumber(r.documentNumber());
            d.setDocumentUrl(files.isEmpty()?r.documentKey():files.get(0).documentKeys().get(0)); d.setPartsJson(DocumentParts.write(files));
            d.setPartsDefinitionJson(DocumentParts.write(type.effectiveParts())); d.setIssuedDate(r.issuedDate()); d.setExpiryDate(r.expiryDate());
            d.setVerificationStatus("APPROVED"); d.setVerifiedBy(reviewer); d.setVerifiedAt(now); d.setRejectionReason(null);
        } else if(t.row() instanceof ProviderCustomFieldSubmission a) {
            a.setValueJson(json(payload.get("value"))); a.setVerificationStatus("APPROVED"); a.setReviewedBy(reviewer); a.setReviewedAt(now); a.setReviewNote(null);
        } else if(t.row() instanceof ProviderProfessionalCertificate c) {
            var r=body(payload,ProfessionalCertificateRequest.class); c.setName(r.name()); c.setIssuingOrganization(r.issuingOrganization()); c.setCertificateNumber(r.certificateNumber());
            c.setIssuedDate(r.issuedDate()); c.setExpiryDate(r.expiryDate()); c.setDocumentKey(r.documentKey()); c.setVerificationStatus("APPROVED"); c.setVerifiedBy(reviewer); c.setVerifiedAt(now); c.setRejectionReason(null);
        } else if(t.row() instanceof ProviderEducationQualification e) {
            var r=body(payload,EducationQualificationRequest.class); e.setQualificationName(r.qualificationName()); e.setInstituteName(r.instituteName()); e.setFieldOfStudy(r.fieldOfStudy());
            e.setStartDate(r.startDate()); e.setCompletionDate(r.completionDate()); e.setResult(r.result()); e.setDocumentKey(r.documentKey()); e.setVerificationStatus("APPROVED"); e.setVerifiedBy(reviewer); e.setVerifiedAt(now); e.setRejectionReason(null);
        }
    }
    private void dateMode(String mode,LocalDate value) { if("REQUIRED".equals(mode) && value==null || "DISABLED".equals(mode) && value!=null) fail(HttpStatus.BAD_REQUEST,"INVALID_EVIDENCE_DATES","Date does not match document schema"); }
    private void dates(LocalDate first,LocalDate last) { if(first!=null && last!=null && last.isBefore(first)) fail(HttpStatus.BAD_REQUEST,"INVALID_EVIDENCE_DATES","End/expiry date must follow start/issue date"); }
    private <T> T body(JsonNode data,Class<T> cls) {
        T value;
        try { value=mapper.readerFor(cls).with(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).readValue(data); } catch(Exception bad) { throw new ApiException(HttpStatus.BAD_REQUEST,"INVALID_EVIDENCE_PAYLOAD","Payload does not match the target schema"); }
        var errors=validator.validate(value); if(!errors.isEmpty()) fail(HttpStatus.BAD_REQUEST,"INVALID_EVIDENCE_PAYLOAD",errors.iterator().next().getPropertyPath()+": "+errors.iterator().next().getMessage()); return value;
    }
    private ProviderEvidenceRevision row(ServiceProvider provider,String kind,Long targetId,String key,String operation,JsonNode payload,JsonNode before,String base,String schema,String prior) {
        var r=new ProviderEvidenceRevision(); r.setRevisionId(UUID.randomUUID().toString()); r.setUserId(provider.getUserId()); r.setProviderId(provider.getServiceProviderId()); r.setKind(kind); r.setTargetId(targetId);
        r.setOperation(operation); r.setPriorRevisionId(prior); r.setIdempotencyKey(key); r.setPayloadHash(hash(payload)); r.setBaseHash(base); r.setSchemaHash(schema); r.setPayloadJson(json(payload)); r.setBeforeJson(json(before)); r.setSubmittedAt(Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MICROS)); r.setState("PENDING"); return r;
    }
    private ProviderEvidenceRevision ownedRevision(Long user,String id) { return revisions.findById(id).filter(r -> user.equals(r.getUserId())).orElseThrow(this::missing); }
    private Revision view(ProviderEvidenceRevision r) { return new Revision(r.getRevisionId(),r.getUserId(),r.getProviderId(),r.getKind(),r.getTargetId(),r.getOperation(),r.getPriorRevisionId(),r.getBaseRevisionId(),read(r.getPayloadJson()),r.getState(),r.getRetainedState(),r.getSubmittedAt(),r.getReviewedBy(),r.getReviewedAt(),r.getReviewNote()); }
    private JsonNode snapshot(Object value) { return mapper.valueToTree(value); }
    private String json(JsonNode node) { try { return mapper.writeValueAsString(node); } catch(Exception e) { throw new IllegalStateException("Cannot serialize evidence",e); } }
    private JsonNode read(String raw) { try { return mapper.readTree(raw); } catch(Exception e) { throw new IllegalStateException("Invalid stored evidence",e); } }
    private String hash(JsonNode node) { try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(json(canonical(node)).getBytes(StandardCharsets.UTF_8))); } catch(Exception e) { throw new IllegalStateException(e); } }
    private JsonNode canonical(JsonNode node) {
        if(node.isObject()) { var result=mapper.createObjectNode(); var names=new TreeSet<String>(); node.fieldNames().forEachRemaining(names::add); names.forEach(n -> result.set(n,canonical(node.get(n)))); return result; }
        if(node.isArray()) { var result=mapper.createArrayNode(); node.forEach(n -> result.add(canonical(n))); return result; } return node;
    }
    private Set<String> fileKeys(JsonNode node) {
        var keys=new TreeSet<String>(); if(node==null) return keys;
        if(node.isTextual()) { String text=node.asText(); if(text.startsWith("providers/")) keys.add(text); else if(text.startsWith("{") || text.startsWith("[")) { try { keys.addAll(fileKeys(mapper.readTree(text))); } catch(Exception ignored) {} } }
        else if(node.isContainerNode()) node.forEach(n -> keys.addAll(fileKeys(n))); return keys;
    }
    private String trim(String value) { return value==null || value.isBlank()?null:value.trim(); }
    private String unquote(String value) { return value==null?"":value.replace("\"",""); }
    private ApiException missing() { return new ApiException(HttpStatus.NOT_FOUND,"EVIDENCE_NOT_FOUND","Evidence was not found"); }
    private void fail(HttpStatus status,String code,String message) { throw new ApiException(status,code,message); }
}
