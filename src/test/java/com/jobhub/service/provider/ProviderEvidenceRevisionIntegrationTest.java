package com.jobhub.service.provider;

import com.jobhub.dto.provider.*;
import com.jobhub.dto.provider.ProviderEvidenceApi.*;
import com.jobhub.entity.provider.*;
import com.jobhub.exception.ApiException;
import com.jobhub.service.upload.S3PrivateDocumentService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import java.util.*;
import java.util.concurrent.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Uses the same real transactions and schema as the initial-enrollment integration tests. */
class ProviderEvidenceRevisionIntegrationTest extends RegistrationSubmissionIntegrationTest {
    @Autowired ProviderEvidenceRevisionService evidence;
    @Autowired ProviderEvidenceUploadService evidenceUploads;
    @Autowired ProviderEvidenceRetentionService retention;
    @Autowired com.jobhub.repository.provider.ProviderProfessionalCertificateRepository certificates;
    @Autowired com.jobhub.repository.provider.ProviderEducationQualificationRepository education;
    @Autowired com.jobhub.repository.job.JobRepository jobs;
    @Autowired com.jobhub.repository.auth.UserRepository users;
    @Autowired org.springframework.transaction.PlatformTransactionManager transactionManager;
    @Autowired ProviderDocumentService legacyDocuments;

    ServiceProviderDocument approvedDocument() {
        var type=new DocumentType(); type.setName("Professional proof"); type.setStatus("ACTIVE"); type=documentTypes.saveAndFlush(type);
        var d=new ServiceProviderDocument(); d.setServiceProviderId(provider.getServiceProviderId()); d.setDocumentTypeId(type.getDocumentTypeId());
        d.setDocumentName("Existing approved"); d.setDocumentUrl("providers/"+provider.getUserId()+"/documents/"+UUID.randomUUID()+".pdf"); d.setVerificationStatus("APPROVED");
        return documents.saveAndFlush(d);
    }
    Change replacement(ServiceProviderDocument d,String name) {
        String key=evidenceUploads.upload(provider.getUserId(),UUID.randomUUID().toString(),new org.springframework.mock.web.MockMultipartFile("file","proof.pdf","application/pdf","%PDF-test".getBytes())).key();
        when(storage.inspectProviderFile(provider.getUserId(),key)).thenReturn(new S3PrivateDocumentService.CustomerFile("application/pdf",9));
        return new Change("REPLACE",mapper.valueToTree(new ProviderDocumentRequest(d.getDocumentTypeId(),name,null,key,null,null)),null);
    }
    Revision submit(ServiceProviderDocument d,Change change) {
        var h=evidence.history(provider.getUserId(),"DOCUMENT",d.getDocumentId());
        return evidence.submit(provider.getUserId(),"DOCUMENT",d.getDocumentId(),UUID.randomUUID().toString(),h.effectiveHash(),change);
    }
    @Test void pendingReplacementDoesNotChangeApprovedReadAndApprovalPromotesAtomically() {
        var d=approvedDocument(); var change=replacement(d,"Replacement"); var revision=submit(d,change);
        assertThat(revision.userId()).isEqualTo(provider.getUserId()); assertThat(revision.providerId()).isEqualTo(provider.getServiceProviderId());
        assertThat(mapper.valueToTree(revision).path("providerId").asLong()).isEqualTo(provider.getServiceProviderId());
        assertThat(documents.findById(d.getDocumentId()).orElseThrow().getDocumentName()).isEqualTo("Existing approved");
        assertThat(documents.findById(d.getDocumentId()).orElseThrow().getVerificationStatus()).isEqualTo("APPROVED");
        var approved=evidence.review(-1L,revision.revisionId(),new Decision("APPROVED",null));
        assertThat(approved.state()).isEqualTo("APPROVED");
        assertThat(documents.findById(d.getDocumentId()).orElseThrow().getDocumentName()).isEqualTo("Replacement");
        var h=evidence.history(provider.getUserId(),"DOCUMENT",d.getDocumentId());
        assertThat(h.effectiveRevisionId()).isEqualTo(revision.revisionId()); assertThat(h.revisions()).hasSize(2);
        assertThat(h.revisions().get(0).payload().path("documentName").asText()).isEqualTo("Existing approved");
        assertThat(evidence.review(-1L,revision.revisionId(),new Decision("APPROVED",null))).isEqualTo(approved);
    }
    @Test void rejectionPreservesEffectiveDataAndExplicitResubmissionHasImmutableParent() {
        var d=approvedDocument(); var revision=submit(d,replacement(d,"Rejected replacement"));
        evidence.review(-1L,revision.revisionId(),new Decision("REJECTED","Proof unreadable"));
        assertThat(documents.findById(d.getDocumentId()).orElseThrow().getDocumentName()).isEqualTo("Existing approved");
        var corrected=replacement(d,"Corrected replacement");
        var resubmission=submit(d,new Change("RESUBMIT",corrected.payload(),revision.revisionId()));
        assertThat(resubmission.priorRevisionId()).isEqualTo(revision.revisionId());
        assertThat(evidence.get(provider.getUserId(),revision.revisionId()).payload().path("documentName").asText()).isEqualTo("Rejected replacement");
    }
    @Test void retryConflictsAndForeignAccessCannotCreateAnotherRevision() {
        var d=approvedDocument(); var h=evidence.history(provider.getUserId(),"DOCUMENT",d.getDocumentId()); String key=UUID.randomUUID().toString();
        var input=replacement(d,"Replacement"); var first=evidence.submit(provider.getUserId(),"DOCUMENT",d.getDocumentId(),key,h.effectiveHash(),input);
        assertThat(evidence.submit(provider.getUserId(),"DOCUMENT",d.getDocumentId(),key,h.effectiveHash(),input)).isEqualTo(first);
        assertThatThrownBy(() -> evidence.submit(provider.getUserId(),"DOCUMENT",d.getDocumentId(),key,h.effectiveHash(),replacement(d,"Different"))).isInstanceOf(ApiException.class).extracting("code").isEqualTo("IDEMPOTENCY_CONFLICT");
        assertThatThrownBy(() -> evidence.get(provider.getUserId()+1,first.revisionId())).isInstanceOf(ApiException.class).extracting("code").isEqualTo("EVIDENCE_NOT_FOUND");
        assertThatThrownBy(() -> evidence.review(provider.getUserId(),first.revisionId(),new Decision("APPROVED",null))).isInstanceOf(ApiException.class).extracting("code").isEqualTo("SELF_REVIEW_FORBIDDEN");
    }
    @Test void interveningLegacyWritePreventsStalePromotion() {
        var d=approvedDocument(); var revision=submit(d,replacement(d,"Pending"));
        jdbc.update("UPDATE service_provider_document SET document_name='Concurrent legacy value' WHERE document_id=?",d.getDocumentId());
        assertThatThrownBy(() -> evidence.review(-1L,revision.revisionId(),new Decision("APPROVED",null))).isInstanceOf(ApiException.class).extracting("code").isEqualTo("EVIDENCE_CHANGED");
        assertThat(evidence.get(provider.getUserId(),revision.revisionId()).state()).isEqualTo("PENDING");
        assertThat(documents.findById(d.getDocumentId()).orElseThrow().getDocumentName()).isEqualTo("Concurrent legacy value");
    }
    @Test void historicalReplacementFilesRemainReferencedForCleanup() {
        var d=approvedDocument(); var revision=submit(d,replacement(d,"New evidence"));
        evidence.review(-1L,revision.revisionId(),new Decision("APPROVED",null));
        var store=new RegistrationSubmissionStore(jdbc);
        assertThat(store.isReferenced(d.getDocumentUrl())).isTrue();
        assertThat(store.isReferenced(revision.payload().path("documentKey").asText())).isTrue();
    }
    @Test void concurrentReviewersCannotPromoteAndRejectTheSameRevision() throws Exception {
        var d=approvedDocument(); var revision=submit(d,replacement(d,"Concurrent")); var pool=Executors.newFixedThreadPool(2);
        try {
            Callable<Boolean> approve=() -> { try { evidence.review(-1L,revision.revisionId(),new Decision("APPROVED",null)); return true; } catch(ApiException conflict) { return false; } };
            Callable<Boolean> reject=() -> { try { evidence.review(-2L,revision.revisionId(),new Decision("REJECTED","Invalid")); return true; } catch(ApiException conflict) { return false; } };
            var results=pool.invokeAll(List.of(approve,reject)); assertThat((results.get(0).get(20,TimeUnit.SECONDS)?1:0)+(results.get(1).get(20,TimeUnit.SECONDS)?1:0)).isEqualTo(1);
        } finally { pool.shutdownNow(); }
    }
    @Test void ongoingBookingDefersPromotionAndPreservesCustomerVisibleAnswer() {
        var field=field(option,"TEXT"); var session=begin(option);
        var registration=service.submit(provider.getUserId(),session.submissionId(),new RegistrationSubmissionApi.Submit(session.configurationRevision(),body(option,List.of(),List.of(new ProviderCustomSubmissionRequest.Entry(field.getFieldId(),mapper.valueToTree("Approved live value"))))));
        var answer=answers.findAllByAssignmentId(registration.assignmentId()).get(0); answer.setVerificationStatus("APPROVED"); answer=answers.saveAndFlush(answer);
        var history=evidence.history(provider.getUserId(),"ANSWER",answer.getSubmissionId());
        var revision=evidence.submit(provider.getUserId(),"ANSWER",answer.getSubmissionId(),UUID.randomUUID().toString(),history.effectiveHash(),new Change("REPLACE",mapper.createObjectNode().put("value","Replacement value"),null));
        assertThat(answers.findById(answer.getSubmissionId()).orElseThrow().getValueJson()).contains("Approved live value");
        var booking=new com.jobhub.entity.job.Job(); booking.setAssignedServiceProviderId(provider.getServiceProviderId()); booking.setJobStatus("IN_PROGRESS"); booking=jobs.saveAndFlush(booking);
        assertThatThrownBy(() -> evidence.review(-1L,revision.revisionId(),new Decision("APPROVED",null))).isInstanceOf(ApiException.class).extracting("code").isEqualTo("EVIDENCE_IN_USE");
        assertThat(answers.findById(answer.getSubmissionId()).orElseThrow().getValueJson()).contains("Approved live value");
        booking.setJobStatus("COMPLETED"); jobs.saveAndFlush(booking);
        evidence.review(-1L,revision.revisionId(),new Decision("APPROVED",null));
        assertThat(answers.findById(answer.getSubmissionId()).orElseThrow().getValueJson()).contains("Replacement value");
    }
    @Test void certificateRenewalAndEducationCorrectionPreserveStableIdsAndReviewedHistory() {
        type.setCertificateRequirement("OPTIONAL"); type.setEducationRequirement("OPTIONAL"); types.saveAndFlush(type);
        var session=begin(option); var registration=service.submit(provider.getUserId(),session.submissionId(),submitBody(session,option));
        var certificate=new ProviderProfessionalCertificate(); certificate.setAssignmentId(registration.assignmentId()); certificate.setName("Original certificate"); certificate.setIssuingOrganization("Institute"); certificate.setVerificationStatus("APPROVED"); certificate.setExpiryDate(java.time.LocalDate.of(2026,1,1)); certificate.setDocumentKey("providers/"+provider.getUserId()+"/documents/"+UUID.randomUUID()+".pdf"); certificate=certificates.saveAndFlush(certificate);
        String key=evidenceUploads.upload(provider.getUserId(),UUID.randomUUID().toString(),new org.springframework.mock.web.MockMultipartFile("file","renew.pdf","application/pdf","%PDF-test".getBytes())).key();
        when(storage.inspectProviderFile(provider.getUserId(),key)).thenReturn(new S3PrivateDocumentService.CustomerFile("application/pdf",9));
        var payload=mapper.createObjectNode().put("name","Renewed certificate").put("issuingOrganization","Institute").put("documentKey",key).put("expiryDate","2030-01-01");
        var h=evidence.history(provider.getUserId(),"CERTIFICATE",certificate.getCertificateId());
        var revision=evidence.submit(provider.getUserId(),"CERTIFICATE",certificate.getCertificateId(),UUID.randomUUID().toString(),h.effectiveHash(),new Change("RENEW",payload,null));
        assertThat(certificates.findById(certificate.getCertificateId()).orElseThrow().getName()).isEqualTo("Original certificate");
        evidence.review(-1L,revision.revisionId(),new Decision("APPROVED",null));
        assertThat(certificates.findById(certificate.getCertificateId()).orElseThrow().getExpiryDate()).isEqualTo(java.time.LocalDate.of(2030,1,1));
        var e=new ProviderEducationQualification(); e.setAssignmentId(registration.assignmentId()); e.setQualificationName("Original degree"); e.setInstituteName("University"); e.setVerificationStatus("APPROVED"); e=education.saveAndFlush(e);
        var eh=evidence.history(provider.getUserId(),"EDUCATION",e.getEducationId());
        var correction=evidence.submit(provider.getUserId(),"EDUCATION",e.getEducationId(),UUID.randomUUID().toString(),eh.effectiveHash(),new Change("CORRECT",mapper.createObjectNode().put("qualificationName","Corrected degree").put("instituteName","University"),null));
        evidence.review(-1L,correction.revisionId(),new Decision("REJECTED","Need evidence"));
        assertThat(education.findById(e.getEducationId()).orElseThrow().getQualificationName()).isEqualTo("Original degree");
    }
    @Test void onlyOptionalUnapprovedQualificationsWithoutBookingReferencesCanBeDeleted() {
        type.setCertificateRequirement("OPTIONAL"); types.saveAndFlush(type); var s=begin(option); var receipt=service.submit(provider.getUserId(),s.submissionId(),submitBody(s,option));
        var c=new ProviderProfessionalCertificate(); c.setAssignmentId(receipt.assignmentId()); c.setName("Mistaken addition"); c.setVerificationStatus("REJECTED"); c=certificates.saveAndFlush(c);
        var history=evidence.history(provider.getUserId(),"CERTIFICATE",c.getCertificateId());
        var deletion=evidence.submit(provider.getUserId(),"CERTIFICATE",c.getCertificateId(),UUID.randomUUID().toString(),history.effectiveHash(),new Change("DELETE",mapper.createObjectNode(),null));
        assertThat(certificates.findById(c.getCertificateId())).isPresent();
        evidence.review(-1L,deletion.revisionId(),new Decision("APPROVED",null));
        assertThat(certificates.findById(c.getCertificateId())).isEmpty();
        assertThat(evidence.history(provider.getUserId(),"CERTIFICATE",c.getCertificateId()).effective().isNull()).isTrue();
        var document=approvedDocument();
        assertThatThrownBy(() -> submit(document,new Change("DELETE",mapper.createObjectNode(),null))).isInstanceOf(ApiException.class).extracting("code").isEqualTo("EVIDENCE_DELETE_PROTECTED");
    }
    @Test void evidenceUploadsRetrySafelyAndOnlyUnreferencedExpiredObjectsAreCollected() {
        String client=UUID.randomUUID().toString(); var file=new org.springframework.mock.web.MockMultipartFile("file","proof.pdf","application/pdf","%PDF-test".getBytes());
        var first=evidenceUploads.upload(provider.getUserId(),client,file);
        assertThat(evidenceUploads.upload(provider.getUserId(),client,file)).isEqualTo(first);
        assertThatThrownBy(() -> evidenceUploads.upload(provider.getUserId(),client,new org.springframework.mock.web.MockMultipartFile("file","proof.pdf","application/pdf","%PDF-other".getBytes())))
                .isInstanceOf(ApiException.class).extracting("code").isEqualTo("UPLOAD_RETRY_CONFLICT");
        jdbc.update("UPDATE provider_evidence_upload SET expires_at=? WHERE user_id=?",java.sql.Timestamp.valueOf("2000-01-01 00:00:00"),provider.getUserId());
        evidenceUploads.cleanup(); verify(storage).deleteEvidenceObject(first.key());
        assertThat(jdbc.queryForObject("SELECT state FROM provider_evidence_upload WHERE user_id=? AND client_file_id=?",String.class,provider.getUserId(),client)).isEqualTo("DELETED");
    }
    @Test void deletedAccountErasureIsPolicyControlledAndKeepsOnlyAuditMetadata() {
        var user=new com.jobhub.entity.auth.User(); user.setUsername("retention-"+UUID.randomUUID()); user.setStatus("ACTIVE"); user=users.saveAndFlush(user);
        provider.setUserId(user.getUserId()); provider=providers.saveAndFlush(provider);
        var d=approvedDocument(); var revision=submit(d,replacement(d,"Sensitive replacement"));
        evidence.review(-1L,revision.revisionId(),new Decision("APPROVED",null));
        jdbc.update("UPDATE `user` SET status='DELETED',updated_at=? WHERE user_id=?",java.sql.Timestamp.valueOf("2000-01-01 00:00:00"),user.getUserId());
        jdbc.update("UPDATE service_provider SET status='DELETED' WHERE service_provider_id=?",provider.getServiceProviderId());
        retention.cleanup();
        assertThat(jdbc.queryForObject("SELECT state FROM provider_evidence_revision WHERE revision_id=?",String.class,revision.revisionId())).isEqualTo("APPROVED");
        org.springframework.test.util.ReflectionTestUtils.setField(retention,"enabled",true);
        try { retention.cleanup(); } finally { org.springframework.test.util.ReflectionTestUtils.setField(retention,"enabled",false); }
        assertThat(jdbc.queryForObject("SELECT state FROM provider_evidence_revision WHERE revision_id=?",String.class,revision.revisionId())).isEqualTo("ERASED");
        assertThat(jdbc.queryForObject("SELECT payload_json FROM provider_evidence_revision WHERE revision_id=?",String.class,revision.revisionId())).isEqualTo("{}");
        assertThat(jdbc.queryForObject("SELECT retained_state FROM provider_evidence_revision WHERE revision_id=?",String.class,revision.revisionId())).isEqualTo("APPROVED");
        assertThat(documents.findById(d.getDocumentId())).isEmpty();
        verify(storage).deleteEvidenceObject(revision.payload().path("documentKey").asText());
    }
    @Test void bookingCreationAndPromotionShareTheProviderLock() throws Exception {
        var d=approvedDocument(); var revision=submit(d,replacement(d,"Deferred replacement"));
        var locked=new CountDownLatch(1); var release=new CountDownLatch(1); var pool=Executors.newFixedThreadPool(2);
        try {
            var booking=pool.submit(() -> new org.springframework.transaction.support.TransactionTemplate(transactionManager).execute(status -> {
                customerAvailability.lockProviders(List.of(provider.getServiceProviderId())); locked.countDown();
                try { if(!release.await(10,TimeUnit.SECONDS)) throw new IllegalStateException("No release"); } catch(InterruptedException e) { throw new IllegalStateException(e); }
                var job=new com.jobhub.entity.job.Job(); job.setAssignedServiceProviderId(provider.getServiceProviderId()); job.setJobStatus("IN_PROGRESS"); return jobs.saveAndFlush(job).getJobId();
            }));
            assertThat(locked.await(10,TimeUnit.SECONDS)).isTrue();
            var review=pool.submit(() -> { try { evidence.review(-1L,revision.revisionId(),new Decision("APPROVED",null)); return "PROMOTED"; } catch(ApiException conflict) { return conflict.getCode(); } });
            assertThatThrownBy(() -> review.get(250,TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
            release.countDown(); assertThat(booking.get(20,TimeUnit.SECONDS)).isNotNull();
            assertThat(review.get(20,TimeUnit.SECONDS)).isEqualTo("EVIDENCE_IN_USE");
            assertThat(documents.findById(d.getDocumentId()).orElseThrow().getDocumentName()).isEqualTo("Existing approved");
        } finally { release.countDown(); pool.shutdownNow(); }
    }
    @Test void managedEvidenceCannotBeOverwrittenOrReviewedThroughLegacyEndpoints() {
        var d=approvedDocument(); var revision=submit(d,replacement(d,"Pending replacement"));
        var legacy=new ProviderDocumentRequest(d.getDocumentTypeId(),"Unsafe overwrite",null,d.getDocumentUrl(),null,null);
        assertThatThrownBy(() -> legacyDocuments.addDocument(provider.getUserId(),legacy)).isInstanceOf(com.jobhub.exception.ConflictException.class).extracting("code").isEqualTo("EVIDENCE_REVIEW_REQUIRED");
        assertThatThrownBy(() -> legacyDocuments.review(d.getDocumentId(),-1L,new DocumentReviewRequest("REJECTED","Wrong endpoint")))
                .isInstanceOf(com.jobhub.exception.ConflictException.class).extracting("code").isEqualTo("EVIDENCE_REVIEW_REQUIRED");
        assertThat(documents.findById(d.getDocumentId()).orElseThrow().getDocumentName()).isEqualTo("Existing approved");
        evidence.review(-1L,revision.revisionId(),new Decision("APPROVED",null));
        assertThat(documents.findById(d.getDocumentId()).orElseThrow().getDocumentName()).isEqualTo("Pending replacement");
    }
    @Test void unknownLegacyProofLocationHoldsErasureUntilItCanBeInventoried() {
        var user=new com.jobhub.entity.auth.User(); user.setUsername("legacy-retention-"+UUID.randomUUID()); user.setStatus("ACTIVE"); user=users.saveAndFlush(user);
        provider.setUserId(user.getUserId()); provider=providers.saveAndFlush(provider);
        var document=approvedDocument(); document.setDocumentUrl("https://legacy.invalid/proof.pdf"); document=documents.saveAndFlush(document);
        jdbc.update("UPDATE `user` SET status='DELETED',updated_at=? WHERE user_id=?",java.sql.Timestamp.valueOf("2000-01-01 00:00:00"),user.getUserId());
        jdbc.update("UPDATE service_provider SET status='DELETED' WHERE service_provider_id=?",provider.getServiceProviderId());
        org.springframework.test.util.ReflectionTestUtils.setField(retention,"enabled",true);
        try { retention.cleanup(); } finally { org.springframework.test.util.ReflectionTestUtils.setField(retention,"enabled",false); }
        assertThat(documents.findById(document.getDocumentId())).isPresent();
        verify(storage,never()).deleteEvidenceObject(anyString());
    }
}
