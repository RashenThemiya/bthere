package com.jobhub.service.provider;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.TextNode;
import com.jobhub.dto.provider.*;
import com.jobhub.dto.provider.RegistrationSubmissionApi.*;
import com.jobhub.entity.provider.*;
import com.jobhub.exception.*;
import com.jobhub.repository.provider.*;
import com.jobhub.service.audit.AuditService;
import com.jobhub.service.upload.S3PrivateDocumentService;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.mock.web.MockMultipartFile;
import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@DataJpaTest(properties={"spring.flyway.enabled=false","spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.datasource.url=jdbc:h2:mem:registration;MODE=MySQL;NON_KEYWORDS=USER;DB_CLOSE_DELAY=-1",
        "spring.datasource.driver-class-name=org.h2.Driver","spring.datasource.username=sa","spring.datasource.password=",
        "spring.jpa.show-sql=false","spring.jpa.properties.hibernate.format_sql=false",
        "logging.level.org.hibernate.SQL=OFF","logging.level.org.hibernate.orm.jdbc.bind=OFF","logging.level.org.springframework=ERROR"},showSql=false)
@Import({RegistrationSubmissionIntegrationTest.Config.class,RegistrationSubmissionService.class,RegistrationSubmissionStore.class,
        ProviderTypeService.class,ServiceOptionService.class,ProviderDocumentService.class,DocumentPartService.class,
        ProviderQualificationService.class,ProviderAvailabilityService.class,ProviderOptionAvailabilityService.class,
        ServiceCustomFieldService.class,ServiceSetupService.class,ProviderProfileFields.class,
        ProviderOnboardingService.class,ProviderCompletionCalculator.class,ProviderServiceApprovalService.class,
        com.jobhub.service.customer.CustomerAvailabilityService.class,ProviderEvidenceRevisionService.class,
        com.jobhub.repository.account.AccountDeletionQueries.class,ProviderEvidenceUploadService.class,ProviderEvidenceRetentionService.class,ProviderEvidenceLegacyGuard.class})
@Transactional(propagation=Propagation.NOT_SUPPORTED)
@AutoConfigureTestDatabase(replace=AutoConfigureTestDatabase.Replace.NONE)
class RegistrationSubmissionIntegrationTest {
    @org.springframework.test.context.DynamicPropertySource
    static void disposableMysql(org.springframework.test.context.DynamicPropertyRegistry properties) {
        String url=System.getenv("EVIDENCE_TEST_MYSQL_URL");
        if(url==null) return;
        if(!url.matches("jdbc:mysql://127\\.0\\.0\\.1:33119/carehub_test(?:\\?.*)?")) throw new IllegalArgumentException("Only the isolated local evidence MySQL database is allowed");
        properties.add("spring.datasource.url",() -> url);
        properties.add("spring.datasource.driver-class-name",() -> "com.mysql.cj.jdbc.Driver");
        properties.add("spring.datasource.username",() -> "root");
        properties.add("spring.datasource.password",() -> "");
    }
    @TestConfiguration static class Config {
        @Bean ObjectMapper objectMapper() { return new ObjectMapper().findAndRegisterModules(); }
        @Bean jakarta.validation.Validator validator() { return new org.springframework.validation.beanvalidation.LocalValidatorFactoryBean(); }
    }
    @MockitoBean ProviderProfileService profiles;
    @MockitoBean AuditService audit;
    @MockitoBean S3PrivateDocumentService storage;
    @Autowired RegistrationSubmissionService service;
    @Autowired JdbcTemplate jdbc;
    @Autowired ServiceProviderRepository providers;
    @Autowired ServiceProviderTypeRepository types;
    @Autowired ServiceOptionRepository options;
    @Autowired ServiceCustomFieldRepository fields;
    @Autowired ServiceProviderTypeAssignmentRepository assignments;
    @Autowired ProviderServiceOptionRepository selected;
    @Autowired DocumentTypeRepository documentTypes;
    @Autowired ServiceTypeDocumentRequirementRepository requirements;
    @Autowired ServiceProviderDocumentRepository documents;
    @Autowired ProviderCustomFieldSubmissionRepository answers;
    @Autowired ObjectMapper mapper;
    @Autowired ServiceProviderMarketRepository providerMarkets;
    @Autowired com.jobhub.service.customer.CustomerAvailabilityService customerAvailability;
    @Autowired ProviderOptionAvailabilityService optionAvailability;
    ServiceProvider provider;
    ServiceProviderType type;
    ServiceOption option;
    @BeforeEach void setup() throws Exception {
        jdbc.execute("DROP TABLE IF EXISTS provider_registration_upload");
        jdbc.execute("DROP TABLE IF EXISTS provider_registration_submission");
        String sql=new String(getClass().getResourceAsStream("/db/migration/V015__registration_submission.sql").readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);
        for(String statement:sql.split(";")) if(statement.contains("CREATE TABLE")) jdbc.execute(statement);
        String revisionSql=new String(getClass().getResourceAsStream("/db/migration/V017__provider_evidence_revisions.sql").readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);
        for(String statement:revisionSql.split(";")) if(statement.contains("CREATE TABLE provider_evidence_upload")) jdbc.execute(statement.replace("CREATE TABLE provider_evidence_upload","CREATE TABLE IF NOT EXISTS provider_evidence_upload"));
        String retentionSql=new String(getClass().getResourceAsStream("/db/migration/V018__evidence_retention_queue.sql").readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);
        for(String statement:retentionSql.split(";")) if(statement.contains("CREATE TABLE provider_evidence_gc")) jdbc.execute(statement.replace("CREATE TABLE provider_evidence_gc","CREATE TABLE IF NOT EXISTS provider_evidence_gc"));
        provider=new ServiceProvider(); provider.setUserId(new Random().nextLong(1,Long.MAX_VALUE)); provider.setStatus("ACTIVE"); provider.setVerificationStatus("APPROVED"); provider=providers.saveAndFlush(provider);
        when(profiles.findByUserId(anyLong())).thenAnswer(call -> providers.findByUserId(call.getArgument(0)).orElseThrow());
        type=new ServiceProviderType(); type.setName("Test "+UUID.randomUUID()); type.setStatus("ACTIVE"); type.setOptionsRequired(true); type.setMinimumOptionSelections(1); type=types.saveAndFlush(type);
        option=createOption();
    }
    ServiceOption createOption() {
        var o=new ServiceOption(); o.setServiceProviderTypeId(type.getServiceProviderTypeId()); o.setStatus("ACTIVE"); o.setName("Option "+UUID.randomUUID()); o.setCode(UUID.randomUUID().toString());
        o.getServiceTypes().add(new ServiceTypeOption(type.getServiceProviderTypeId(),0,"ACTIVE")); return options.saveAndFlush(o);
    }
    Session begin(ServiceOption o) { return service.begin(provider.getUserId(),UUID.randomUUID().toString(),new Begin(type.getServiceProviderTypeId(),List.of(o.getOptionId()),false)); }
    ProviderServiceRegistrationRequest body(ServiceOption o,List<ProviderDocumentRequest> docs, List<ProviderCustomSubmissionRequest.Entry> entries) {
        return new ProviderServiceRegistrationRequest(new ProviderTypeAssignmentRequest(type.getServiceProviderTypeId(),null),
                new UpdateProviderOptionsRequest(List.of(o.getOptionId())),new UpdateProviderLanguagesRequest(List.of()),new UpdateProviderSkillsRequest(List.of()),
                docs,List.of(),List.of(),null,List.of(),List.of(),new ProviderCustomSubmissionRequest(entries));
    }
    Submit submitBody(Session s,ServiceOption o) { return new Submit(s.configurationRevision(),body(o,List.of(),List.of())); }
    ServiceCustomField field(ServiceOption o,String kind) {
        var f=new ServiceCustomField(); f.setServiceProviderTypeId(type.getServiceProviderTypeId()); f.setOptionId(o.getOptionId()); f.setScope("PROVIDER_REQUIREMENT"); f.setCode("FIELD_"+UUID.randomUUID()); f.setLabel("Test field"); f.setStatus("ACTIVE"); f.setFieldType(kind); f.setRequired(true); f.setRequiresApproval(true); return fields.saveAndFlush(f);
    }
    ProviderServiceRegistrationRequest multipleBody(List<Long> ids) {
        return new ProviderServiceRegistrationRequest(new ProviderTypeAssignmentRequest(type.getServiceProviderTypeId(),null),new UpdateProviderOptionsRequest(ids),
                new UpdateProviderLanguagesRequest(List.of()),new UpdateProviderSkillsRequest(List.of()),List.of(),List.of(),List.of(),null,List.of(),List.of(),new ProviderCustomSubmissionRequest(List.of()));
    }
    @Test void independentOptionSchedulesCommitInOneReceiptAndRetryAtomically() {
        type.setAvailabilityEnabled(true); types.saveAndFlush(type); var second=createOption();
        var ids=List.of(option.getOptionId(),second.getOptionId());
        var s=service.begin(provider.getUserId(),UUID.randomUUID().toString(),new Begin(type.getServiceProviderTypeId(),ids,false));
        var monday=new ProviderScheduleRequest(false,false,List.of(new ProviderScheduleRequest.WeeklySlot(java.time.DayOfWeek.MONDAY,java.time.LocalTime.of(9,0),java.time.LocalTime.of(12,0))));
        var friday=new ProviderScheduleRequest(false,true,List.of(new ProviderScheduleRequest.WeeklySlot(java.time.DayOfWeek.FRIDAY,null,null)));
        var request=new Submit(s.configurationRevision(),multipleBody(ids),List.of(new OptionSchedule(ids.get(0),monday,List.of()),new OptionSchedule(ids.get(1),friday,List.of())));
        var receipt=service.submit(provider.getUserId(),s.submissionId(),request);
        assertThat(service.submit(provider.getUserId(),s.submissionId(),request)).isEqualTo(receipt);
        assertThat(optionAvailability.getSchedule(provider.getUserId(),receipt.assignmentId(),ids.get(0)).weeklySlots().get(0).dayOfWeek()).isEqualTo(java.time.DayOfWeek.MONDAY);
        assertThat(optionAvailability.getSchedule(provider.getUserId(),receipt.assignmentId(),ids.get(1)).weeklySlots().get(0).dayOfWeek()).isEqualTo(java.time.DayOfWeek.FRIDAY);
    }
    @Test void invalidSecondOptionScheduleRollsBackEveryOptionAndAssignment() {
        type.setAvailabilityEnabled(true); types.saveAndFlush(type); var second=createOption(); var ids=List.of(option.getOptionId(),second.getOptionId());
        var s=service.begin(provider.getUserId(),UUID.randomUUID().toString(),new Begin(type.getServiceProviderTypeId(),ids,false));
        var good=new ProviderScheduleRequest(true,true,List.of()); var bad=new ProviderScheduleRequest(false,false,List.of());
        assertThatThrownBy(() -> service.submit(provider.getUserId(),s.submissionId(),new Submit(s.configurationRevision(),multipleBody(ids),List.of(new OptionSchedule(ids.get(0),good,List.of()),new OptionSchedule(ids.get(1),bad,List.of())))))
                .isInstanceOf(InvalidFieldsException.class);
        assertThat(assignments.findAllByServiceProviderId(provider.getServiceProviderId())).isEmpty();
        assertThat(selected.findByProviderIdAndOptionId(provider.getServiceProviderId(),ids.get(0))).isEmpty();
        assertThat(service.get(provider.getUserId(),s.submissionId()).state()).isEqualTo("OPEN");
    }
    @Test void optionSchedulesMustCoverSelectionExactlyWithoutDuplicatesOrForeignOptions() {
        var s=begin(option); var good=new ProviderScheduleRequest(true,true,List.of());
        assertThatThrownBy(() -> service.submit(provider.getUserId(),s.submissionId(),new Submit(s.configurationRevision(),body(option,List.of(),List.of()),List.of(new OptionSchedule(999999L,good,List.of())))))
                .isInstanceOf(InvalidFieldsException.class);
        assertThat(assignments.findAllByServiceProviderId(provider.getServiceProviderId())).isEmpty();
    }
    @Test void localDraftSessionDoesNotEnrollAndDuplicateSubmitRecoversTheSameReceipt() {
        var s=begin(option);
        assertThat(assignments.findAllByServiceProviderId(provider.getServiceProviderId())).isEmpty();
        var first=service.submit(provider.getUserId(),s.submissionId(),submitBody(s,option));
        var retry=service.submit(provider.getUserId(),s.submissionId(),submitBody(s,option));
        assertThat(retry).isEqualTo(first);
        assertThat(first.setupComplete()).isTrue(); assertThat(first.verificationStatus()).isEqualTo("PENDING");
        assertThat(service.get(provider.getUserId(),s.submissionId()).receipt()).isEqualTo(first);
        assertThat(selected.findAllByAssignmentId(first.assignmentId())).hasSize(1);
    }
    @Test void missingMandatoryAnswerRollsBackAssignmentAndOptionAndLeavesSessionRetryable() {
        field(option,"TEXT"); var s=begin(option);
        assertThatThrownBy(() -> service.submit(provider.getUserId(),s.submissionId(),submitBody(s,option)))
                .isInstanceOf(InvalidFieldsException.class).hasMessageContaining("Complete all");
        assertThat(assignments.findAllByServiceProviderId(provider.getServiceProviderId())).isEmpty();
        assertThat(service.get(provider.getUserId(),s.submissionId()).state()).isEqualTo("OPEN");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM provider_registration_submission WHERE state='SUBMITTED'",Integer.class)).isZero();
    }
    @Test void dynamicAnswerTypesAreValidatedAndPendingReviewIsACompleteSubmission() {
        var f=field(option,"NUMBER"); var s=begin(option);
        var invalid=new Submit(s.configurationRevision(),body(option,List.of(),List.of(new ProviderCustomSubmissionRequest.Entry(f.getFieldId(),TextNode.valueOf("wrong")))));
        assertThatThrownBy(() -> service.submit(provider.getUserId(),s.submissionId(),invalid)).isInstanceOf(InvalidFieldsException.class);
        var valid=new Submit(s.configurationRevision(),body(option,List.of(),List.of(new ProviderCustomSubmissionRequest.Entry(f.getFieldId(),mapper.valueToTree(5)))));
        var receipt=service.submit(provider.getUserId(),s.submissionId(),valid);
        assertThat(receipt.setupComplete()).isTrue(); assertThat(receipt.verificationStatus()).isEqualTo("PENDING");
        assertThat(answers.findAllByAssignmentId(receipt.assignmentId())).hasSize(1);
    }
    @Test void additionalOptionKeepsApprovedSiblingAndItsCustomerVisibleEvidence() {
        var market=new ServiceProviderMarket(); market.setServiceProviderId(provider.getServiceProviderId()); market.setMarketId(1L); market.setStatus("ACTIVE"); providerMarkets.saveAndFlush(market);
        var first=begin(option); var receipt=service.submit(provider.getUserId(),first.submissionId(),submitBody(first,option));
        var sibling=selected.findAllByAssignmentId(receipt.assignmentId()).get(0); sibling.setVerificationStatus("APPROVED"); sibling.setAdminStatus("APPROVED"); selected.saveAndFlush(sibling);
        var a=assignments.findById(receipt.assignmentId()).orElseThrow(); a.setVerificationStatus("APPROVED"); assignments.saveAndFlush(a);
        assertThat(customerAvailability.qualified(a,option,1L)).isTrue();
        var second=createOption(); var f=field(second,"TEXT"); var session=begin(second);
        var result=service.submit(provider.getUserId(),session.submissionId(),new Submit(session.configurationRevision(),body(second,List.of(),List.of(new ProviderCustomSubmissionRequest.Entry(f.getFieldId(),TextNode.valueOf("new"))))));
        assertThat(result.assignmentId()).isEqualTo(receipt.assignmentId());
        assertThat(selected.findAllByAssignmentId(result.assignmentId())).hasSize(2);
        assertThat(selected.findById(sibling.getProviderOptionId()).orElseThrow().canAcceptBookings()).isTrue();
        assertThat(assignments.findById(result.assignmentId()).orElseThrow().getVerificationStatus()).isEqualTo("APPROVED");
        assertThat(result.verificationStatus()).isEqualTo("PENDING");
        assertThat(customerAvailability.qualified(assignments.findById(result.assignmentId()).orElseThrow(),option,1L)).isTrue();
        assertThat(customerAvailability.qualified(assignments.findById(result.assignmentId()).orElseThrow(),second,1L)).isFalse();
    }
    @Test void rejectsConflictingPayloadAndForeignReceiptAccess() {
        var s=begin(option); service.submit(provider.getUserId(),s.submissionId(),submitBody(s,option));
        assertThatThrownBy(() -> service.submit(provider.getUserId(),s.submissionId(),new Submit("different",body(option,List.of(),List.of()))))
                .isInstanceOf(ApiException.class).hasMessageContaining("another payload");
        assertThatThrownBy(() -> service.get(provider.getUserId()+1,s.submissionId())).isInstanceOf(ApiException.class).hasMessageContaining("not found");
    }
    @Test void sameBeginKeyRecoversAndDifferentSelectionConflicts() {
        var key=UUID.randomUUID().toString(); var request=new Begin(type.getServiceProviderTypeId(),List.of(option.getOptionId()),false);
        var first=service.begin(provider.getUserId(),key,request);
        assertThat(service.byKey(provider.getUserId(),key).submissionId()).isEqualTo(first.submissionId());
        assertThat(service.begin(provider.getUserId(),key,request).submissionId()).isEqualTo(first.submissionId());
        assertThatThrownBy(() -> service.begin(provider.getUserId(),key,new Begin(type.getServiceProviderTypeId(),List.of(option.getOptionId()),true))).isInstanceOf(ApiException.class);
    }
    @Test void storageFailureLeavesADurableReservationAndRetryReusesTheObjectKey() {
        var s=begin(option); var file=new MockMultipartFile("file","proof.pdf","application/pdf","%PDF-test".getBytes());
        doThrow(new IllegalStateException("storage unavailable")).when(storage).uploadRegistrationObject(anyString(),any());
        assertThatThrownBy(() -> service.upload(provider.getUserId(),s.submissionId(),"proof_001",file)).hasMessageContaining("storage unavailable");
        assertThat(jdbc.queryForObject("SELECT state FROM provider_registration_upload WHERE submission_id=?",String.class,s.submissionId())).isEqualTo("RESERVED");
        doReturn(null).when(storage).uploadRegistrationObject(anyString(),any());
        var upload=service.upload(provider.getUserId(),s.submissionId(),"proof_001",file);
        assertThat(service.upload(provider.getUserId(),s.submissionId(),"proof_001",file).uploadId()).isEqualTo(upload.uploadId());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM provider_registration_upload WHERE submission_id=?",Integer.class,s.submissionId())).isEqualTo(1);
    }
    @Test void expiredSessionRejectsSubmissionAndCleanupRetriesStorageFailure() {
        var s=begin(option); var file=new MockMultipartFile("file","proof.pdf","application/pdf","%PDF-test".getBytes());
        var u=service.upload(provider.getUserId(),s.submissionId(),"proof_001",file);
        jdbc.update("UPDATE provider_registration_submission SET expires_at=TIMESTAMP '2000-01-01 00:00:00' WHERE submission_id=?",s.submissionId());
        assertThatThrownBy(() -> service.submit(provider.getUserId(),s.submissionId(),submitBody(s,option))).isInstanceOf(ApiException.class).hasMessageContaining("new submission");
        doThrow(new IllegalStateException("S3 unavailable")).when(storage).deleteRegistrationObject(u.key());
        service.cleanup(); assertThat(jdbc.queryForObject("SELECT state FROM provider_registration_upload WHERE upload_id=?",String.class,u.uploadId())).isEqualTo("READY");
        doNothing().when(storage).deleteRegistrationObject(u.key()); service.cleanup();
        assertThat(jdbc.queryForObject("SELECT state FROM provider_registration_upload WHERE upload_id=?",String.class,u.uploadId())).isEqualTo("DELETED");
    }
    @Test void committedEvidenceSurvivesExpiryCleanupAndApprovedSharedDocumentIsReused() {
        var dt=new DocumentType(); dt.setName("Proof"); dt.setStatus("ACTIVE"); dt=documentTypes.saveAndFlush(dt);
        var req=new ServiceTypeDocumentRequirement(); req.setServiceProviderTypeId(type.getServiceProviderTypeId()); req.setDocumentTypeId(dt.getDocumentTypeId()); req.setMandatory(true); req.setRequiresApproval(true); requirements.saveAndFlush(req);
        var s=begin(option); var u=service.upload(provider.getUserId(),s.submissionId(),"proof_001",new MockMultipartFile("file","proof.pdf","application/pdf","%PDF-test".getBytes()));
        when(storage.inspectProviderFile(provider.getUserId(),u.key())).thenReturn(new S3PrivateDocumentService.CustomerFile("application/pdf",9));
        var body=body(option,List.of(new ProviderDocumentRequest(dt.getDocumentTypeId(),"Proof",null,u.key(),null,null)),List.of());
        var r=service.submit(provider.getUserId(),s.submissionId(),new Submit(s.configurationRevision(),body));
        jdbc.update("UPDATE provider_registration_submission SET expires_at=TIMESTAMP '2000-01-01 00:00:00' WHERE submission_id=?",s.submissionId()); service.cleanup();
        verify(storage,never()).deleteRegistrationObject(u.key());
        var doc=documents.findByServiceProviderIdAndDocumentTypeId(provider.getServiceProviderId(),dt.getDocumentTypeId()).orElseThrow(); doc.setVerificationStatus("APPROVED"); documents.saveAndFlush(doc);
        var extra=createOption(); var session=begin(extra); service.submit(provider.getUserId(),session.submissionId(),submitBody(session,extra));
        assertThat(documents.findById(doc.getDocumentId()).orElseThrow().getVerificationStatus()).isEqualTo("APPROVED");
    }
    @Test void changedConfigurationRejectsWithoutMutation() {
        var s=begin(option); field(option,"TEXT");
        assertThatThrownBy(() -> service.submit(provider.getUserId(),s.submissionId(),submitBody(s,option))).isInstanceOf(ApiException.class).hasMessageContaining("changed");
        assertThat(assignments.findAllByServiceProviderId(provider.getServiceProviderId())).isEmpty();
    }
    @Test void multipartDocumentRequiresAllConfiguredPartsAndRejectsFilesFromAnotherSession() {
        var dt=new DocumentType(); dt.setName("Multipart"); dt.setStatus("ACTIVE");
        dt.setPartsJson(DocumentParts.write(List.of(new DocumentPartDefinition("FRONT","Front",true,1,10,List.of("application/pdf")),
                new DocumentPartDefinition("BACK","Back",true,1,10,List.of("application/pdf")))));
        dt=documentTypes.saveAndFlush(dt);
        var req=new ServiceTypeDocumentRequirement(); req.setServiceProviderTypeId(type.getServiceProviderTypeId()); req.setDocumentTypeId(dt.getDocumentTypeId()); req.setMandatory(true); req.setRequiresApproval(true); requirements.saveAndFlush(req);
        var s=begin(option); var other=begin(option);
        var file=new MockMultipartFile("file","part.pdf","application/pdf","%PDF-test".getBytes());
        var front=service.upload(provider.getUserId(),s.submissionId(),"front_001",file);
        var back=service.upload(provider.getUserId(),s.submissionId(),"back__001",file);
        when(storage.inspectProviderFile(eq(provider.getUserId()),anyString())).thenReturn(new S3PrivateDocumentService.CustomerFile("application/pdf",9));
        var incomplete=new ProviderDocumentRequest(dt.getDocumentTypeId(),"Proof",null,null,null,null,List.of(new DocumentPartFiles("FRONT",List.of(front.key()))));
        assertThatThrownBy(() -> service.submit(provider.getUserId(),s.submissionId(),new Submit(s.configurationRevision(),body(option,List.of(incomplete),List.of()))))
                .isInstanceOf(InvalidFieldsException.class).hasMessageContaining("Invalid registration");
        var complete=new ProviderDocumentRequest(dt.getDocumentTypeId(),"Proof",null,null,null,null,List.of(new DocumentPartFiles("FRONT",List.of(front.key())),new DocumentPartFiles("BACK",List.of(back.key()))));
        assertThatThrownBy(() -> service.submit(provider.getUserId(),other.submissionId(),new Submit(other.configurationRevision(),body(option,List.of(complete),List.of()))))
                .isInstanceOf(ApiException.class).hasMessageContaining("READY upload");
        var receipt=service.submit(provider.getUserId(),s.submissionId(),new Submit(s.configurationRevision(),body(option,List.of(complete),List.of())));
        assertThat(receipt.setupComplete()).isTrue();
        assertThat(documents.findByServiceProviderIdAndDocumentTypeId(provider.getServiceProviderId(),dt.getDocumentTypeId()).orElseThrow().effectiveParts()).hasSize(2);
    }
    @Test void approvedSharedDocumentCannotBeOverwrittenAndOtherProvidersCannotUpload() {
        var dt=new DocumentType(); dt.setName("Approved proof"); dt.setStatus("ACTIVE"); dt=documentTypes.saveAndFlush(dt);
        var req=new ServiceTypeDocumentRequirement(); req.setServiceProviderTypeId(type.getServiceProviderTypeId()); req.setDocumentTypeId(dt.getDocumentTypeId()); req.setMandatory(true); requirements.saveAndFlush(req);
        var doc=new ServiceProviderDocument(); doc.setServiceProviderId(provider.getServiceProviderId()); doc.setDocumentTypeId(dt.getDocumentTypeId()); doc.setDocumentUrl("providers/"+provider.getUserId()+"/documents/approved.pdf"); doc.setVerificationStatus("APPROVED"); doc=documents.saveAndFlush(doc);
        var s=begin(option); var file=new MockMultipartFile("file","part.pdf","application/pdf","%PDF-test".getBytes());
        assertThatThrownBy(() -> service.upload(provider.getUserId()+1,s.submissionId(),"proof_001",file)).isInstanceOf(ApiException.class).hasMessageContaining("not found");
        var u=service.upload(provider.getUserId(),s.submissionId(),"proof_001",file);
        when(storage.inspectProviderFile(provider.getUserId(),u.key())).thenReturn(new S3PrivateDocumentService.CustomerFile("application/pdf",9));
        var input=body(option,List.of(new ProviderDocumentRequest(dt.getDocumentTypeId(),"Replacement",null,u.key(),null,null)),List.of());
        assertThatThrownBy(() -> service.submit(provider.getUserId(),s.submissionId(),new Submit(s.configurationRevision(),input)))
                .isInstanceOf(ApiException.class).hasMessageContaining("replacement");
        assertThat(documents.findById(doc.getDocumentId()).orElseThrow().getDocumentUrl()).endsWith("approved.pdf");
        assertThat(assignments.findAllByServiceProviderId(provider.getServiceProviderId())).isEmpty();
    }
    @Test void legacyIncompleteOptionCanResumeButExplicitlySubmittedOptionCannot() {
        var a=new ServiceProviderTypeAssignment(); a.setServiceProviderId(provider.getServiceProviderId()); a.setServiceProviderTypeId(type.getServiceProviderTypeId()); a.setStatus("ACTIVE"); a.setAdminStatus("ACTIVE"); a.setProviderStatus("ACTIVE"); a.setVerificationStatus("PENDING"); a=assignments.saveAndFlush(a);
        var o=new ProviderServiceOption(); o.setAssignmentId(a.getAssignmentId()); o.setProviderId(provider.getServiceProviderId()); o.setOptionId(option.getOptionId()); o.setVerificationStatus("PENDING"); o.setAdminStatus("PENDING"); o.setProviderStatus("ACTIVE"); selected.saveAndFlush(o);
        var key=UUID.randomUUID().toString(); var s=service.begin(provider.getUserId(),key,new Begin(type.getServiceProviderTypeId(),List.of(option.getOptionId()),true));
        var receipt=service.submit(provider.getUserId(),s.submissionId(),submitBody(s,option));
        assertThat(receipt.assignmentId()).isEqualTo(a.getAssignmentId());
        assertThat(selected.findAllByAssignmentId(a.getAssignmentId())).hasSize(1);
        var second=service.begin(provider.getUserId(),UUID.randomUUID().toString(),new Begin(type.getServiceProviderTypeId(),List.of(option.getOptionId()),true));
        assertThatThrownBy(() -> service.submit(provider.getUserId(),second.submissionId(),submitBody(second,option))).isInstanceOf(ApiException.class).hasMessageContaining("explicit submission");
    }
    @Test void concurrentRetriesCommitExactlyOnce() throws Exception {
        var s=begin(option); var pool=Executors.newFixedThreadPool(2);
        try {
            Callable<Receipt> submit=() -> service.submit(provider.getUserId(),s.submissionId(),submitBody(s,option));
            var results=pool.invokeAll(List.of(submit,submit));
            assertThat(results.get(0).get(30,TimeUnit.SECONDS)).isEqualTo(results.get(1).get(30,TimeUnit.SECONDS));
            assertThat(assignments.findAllByServiceProviderId(provider.getServiceProviderId())).hasSize(1);
        } finally { pool.shutdownNow(); }
    }
    @Test void receiptDatabaseFailureRollsBackAllEnrollmentWrites() {
        var s=begin(option);
        jdbc.execute("ALTER TABLE provider_registration_submission ADD CONSTRAINT fail_receipt CHECK (state <> 'SUBMITTED')");
        assertThatThrownBy(() -> service.submit(provider.getUserId(),s.submissionId(),submitBody(s,option))).isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThat(assignments.findAllByServiceProviderId(provider.getServiceProviderId())).isEmpty();
        assertThat(selected.findByProviderIdAndOptionId(provider.getServiceProviderId(),option.getOptionId())).isEmpty();
        assertThat(service.get(provider.getUserId(),s.submissionId()).state()).isEqualTo("OPEN");
        try(var connection=jdbc.getDataSource().getConnection()) {
            jdbc.execute("ALTER TABLE provider_registration_submission DROP "+(connection.getMetaData().getDatabaseProductName().equals("MySQL")?"CHECK":"CONSTRAINT")+" fail_receipt");
        } catch(java.sql.SQLException error) { throw new IllegalStateException(error); }
        assertThat(service.submit(provider.getUserId(),s.submissionId(),submitBody(s,option)).submissionState()).isEqualTo("SUBMITTED");
    }
    @Test void distinctConcurrentSessionsCannotDuplicateTheSameOption() throws Exception {
        var a=begin(option); var b=begin(option); var pool=Executors.newFixedThreadPool(2);
        try {
            var tasks=List.<Callable<String>>of(() -> attempt(a),() -> attempt(b));
            var results=pool.invokeAll(tasks);
            var outcomes=List.of(results.get(0).get(30,TimeUnit.SECONDS),results.get(1).get(30,TimeUnit.SECONDS));
            assertThat(outcomes.stream().filter("SUBMITTED"::equals).count()).isEqualTo(1);
            assertThat(assignments.findAllByServiceProviderId(provider.getServiceProviderId())).hasSize(1);
        } finally { pool.shutdownNow(); }
    }
    String attempt(Session session) {
        try { return service.submit(provider.getUserId(),session.submissionId(),submitBody(session,option)).submissionState(); }
        catch(ApiException ex) { return "REJECTED"; }
    }
}
