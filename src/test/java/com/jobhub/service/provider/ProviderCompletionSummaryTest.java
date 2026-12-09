package com.jobhub.service.provider;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobhub.dto.provider.ProviderOnboardingResponse;
import com.jobhub.dto.provider.ProviderOnboardingResponse.OptionProgress;
import com.jobhub.dto.provider.ProviderOnboardingResponse.Outstanding;
import com.jobhub.dto.provider.ProviderOnboardingResponse.ServiceProgress;
import com.jobhub.entity.market.Market;
import com.jobhub.entity.provider.*;
import com.jobhub.repository.provider.ServiceProviderTypeAssignmentRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.*;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.*;

/**
 * Completion summary against a real (H2) database: scenarios A-H, edge cases, parity of the original flags with
 * ProviderServiceApprovalService, and query counts.
 */
@DataJpaTest
@TestPropertySource(properties = {"spring.jpa.properties.hibernate.generate_statistics=true",
        "spring.jpa.hibernate.ddl-auto=create-drop", "spring.flyway.enabled=false"})
@Import({ProviderCompletionCalculator.class, ProviderOnboardingService.class, ProviderServiceApprovalService.class,
        ProviderProfileFields.class, ProviderCompletionSummaryTest.Config.class})
class ProviderCompletionSummaryTest {
    @TestConfiguration static class Config { @Bean ObjectMapper objectMapper() { return new ObjectMapper(); } }

    @Autowired EntityManager em;
    @Autowired EntityManagerFactory emf;
    @Autowired ProviderOnboardingService onboarding;
    @Autowired ProviderServiceApprovalService approvals;
    @Autowired ServiceProviderTypeAssignmentRepository assignmentRepository;

    Market market;
    DocumentType nic, licence, police;

    @BeforeEach void catalog() {
        market = persist(new Market(), m -> { m.setName("Sri Lanka"); m.setTimezone("Asia/Colombo"); m.setStatus("ACTIVE"); });
        nic = docType("NIC");
        licence = docType("Driving licence");
        police = docType("Police clearance");
    }

    // ------------------------------------------------------------------ fixtures
    <T> T persist(T entity, Consumer<T> setup) { setup.accept(entity); em.persist(entity); return entity; }

    DocumentType docType(String name) { return persist(new DocumentType(), d -> { d.setName(name); d.setStatus("ACTIVE"); }); }

    ServiceProviderType service(String name, Consumer<ServiceProviderType> extra) {
        return persist(new ServiceProviderType(), t -> {
            t.setName(name); t.setStatus("ACTIVE"); t.setAvailabilityEnabled(true); t.setServiceAreasEnabled(true);
            t.setOptionsRequired(true); t.setMinimumOptionSelections(1);
            t.setCertificateRequirement("DISABLED"); t.setEducationRequirement("DISABLED"); extra.accept(t);
        });
    }

    ServiceOption option(String code, ServiceProviderType owner, Set<String> modes, ServiceProviderType... alsoLinked) {
        return persist(new ServiceOption(), o -> {
            o.setCode(code); o.setName(code); o.setStatus("ACTIVE"); o.setServiceProviderTypeId(owner.getServiceProviderTypeId());
            o.setLocationEnabled(true); o.setDeliveryModes(new LinkedHashSet<>(modes));
            o.getServiceTypes().add(new ServiceTypeOption(owner.getServiceProviderTypeId(), 0, "ACTIVE"));
            for (var t : alsoLinked) o.getServiceTypes().add(new ServiceTypeOption(t.getServiceProviderTypeId(), 0, "ACTIVE"));
        });
    }

    ServiceCustomField field(ServiceProviderType type, ServiceOption option, String code, String fieldType,
                             boolean required, boolean approval, Consumer<ServiceCustomField> extra) {
        return persist(new ServiceCustomField(), f -> {
            f.setServiceProviderTypeId(type.getServiceProviderTypeId());
            if (option != null) f.getOptionIds().add(option.getOptionId());
            f.setScope("PROVIDER_REQUIREMENT"); f.setReuseScope("ASSIGNMENT"); f.setCode(code); f.setLabel(code);
            f.setFieldType(fieldType); f.setRequired(required); f.setRequiresApproval(approval);
            f.setStatus("ACTIVE"); f.setVersion(1); f.setDisplayOrder(1); f.setValueSource("MANUAL"); extra.accept(f);
        });
    }

    void requireDocument(ServiceProviderType type, DocumentType doc, ServiceOption option, boolean mandatory, boolean approval) {
        persist(new ServiceTypeDocumentRequirement(), r -> {
            r.setServiceProviderTypeId(type.getServiceProviderTypeId()); r.setDocumentTypeId(doc.getDocumentTypeId());
            r.setOptionId(option == null ? null : option.getOptionId()); r.setMandatory(mandatory); r.setRequiresApproval(approval);
        });
    }

    ServiceProvider provider() {
        var p = persist(new ServiceProvider(), x -> { x.setUserId(9000L + new Random().nextInt(999)); x.setFirstName("Test"); x.setGender("FEMALE"); });
        persist(new ServiceProviderMarket(), m -> { m.setServiceProviderId(p.getServiceProviderId()); m.setMarketId(market.getMarketId()); m.setStatus("ACTIVE"); });
        return p;
    }

    ServiceProviderTypeAssignment register(ServiceProvider p, ServiceProviderType type) {
        return persist(new ServiceProviderTypeAssignment(), a -> {
            a.setServiceProviderId(p.getServiceProviderId()); a.setServiceProviderTypeId(type.getServiceProviderTypeId());
            a.setStatus("ACTIVE"); a.setProviderStatus("ACTIVE"); a.setAdminStatus("ACTIVE"); a.setVerificationStatus("PENDING");
        });
    }

    ProviderServiceOption select(ServiceProviderTypeAssignment a, ServiceOption o, String verification) {
        return persist(new ProviderServiceOption(), x -> {
            x.setAssignmentId(a.getAssignmentId()); x.setProviderId(a.getServiceProviderId()); x.setOptionId(o.getOptionId());
            x.setProviderStatus("ACTIVE"); x.setAdminStatus(verification); x.setVerificationStatus(verification);
        });
    }

    ProviderCustomFieldSubmission answer(ServiceProviderTypeAssignment a, ServiceCustomField f, String json, String status) {
        return persist(new ProviderCustomFieldSubmission(), s -> {
            s.setAssignmentId(a.getAssignmentId()); s.setFieldId(f.getFieldId()); s.setProviderId(a.getServiceProviderId());
            s.setServiceProviderTypeId(a.getServiceProviderTypeId()); s.setReusableCode(f.getCode());
            s.setReusableFieldType(f.getFieldType()); s.setReuseScope(f.getReuseScope()); s.setValueJson(json);
            s.setVerificationStatus(status);
        });
    }

    ServiceProviderDocument upload(ServiceProvider p, DocumentType d, String status, LocalDate expiry) {
        return persist(new ServiceProviderDocument(), x -> {
            x.setServiceProviderId(p.getServiceProviderId()); x.setDocumentTypeId(d.getDocumentTypeId());
            x.setDocumentUrl("providers/1/documents/x.jpg"); x.setVerificationStatus(status); x.setExpiryDate(expiry);
        });
    }

    void area(ServiceProviderTypeAssignment a, ServiceOption o, String mode) {
        persist(new ServiceProviderServiceArea(), x -> {
            x.setAssignmentId(a.getAssignmentId()); x.setServiceProviderId(a.getServiceProviderId()); x.setOptionId(o.getOptionId());
            x.setDeliveryMode(mode); x.setLocationName("Area"); x.setLatitude(new BigDecimal("6.9")); x.setLongitude(new BigDecimal("79.8"));
            x.setRadiusKm(new BigDecimal("10")); x.setStatus("ACTIVE"); x.setMarketId(market.getMarketId());
        });
    }

    void anyDay(ServiceProviderTypeAssignment a) { a.setAvailableAnyDay(true); a.setAvailableAnyTime(true); }

    ProviderOnboardingResponse last;

    ProviderOnboardingResponse read(ServiceProvider p) {
        em.flush(); em.clear();
        return last = onboarding.get(p.getUserId());
    }

    /** With -Dcompletion.fixtures.dir=..., writes each test's last response as a JSON fixture. */
    @org.junit.jupiter.api.AfterEach void writeFixture(org.junit.jupiter.api.TestInfo info) throws Exception {
        String dir = System.getProperty("completion.fixtures.dir");
        if (dir == null || last == null) return;
        var name = info.getTestMethod().orElseThrow().getName();
        java.nio.file.Files.createDirectories(java.nio.file.Path.of(dir));
        new ObjectMapper().findAndRegisterModules().writerWithDefaultPrettyPrinter()
                .writeValue(java.nio.file.Path.of(dir, name + ".json").toFile(), last);
    }

    static ServiceProgress service(ProviderOnboardingResponse r, Long assignmentId) {
        return r.services().stream().filter(s -> s.assignmentId().equals(assignmentId)).findFirst().orElseThrow();
    }

    static OptionProgress opt(ServiceProgress s, ServiceOption o) {
        return s.options().stream().filter(x -> x.optionId().equals(o.getOptionId())).findFirst().orElseThrow();
    }

    static Outstanding item(List<Outstanding> items, String category, String state) {
        return items.stream().filter(i -> i.category().equals(category) && i.state().equals(state)).findFirst()
                .orElseThrow(() -> new AssertionError("no " + category + "/" + state + " in " + items));
    }

    /** The original flags must equal what approval refresh calculates for the same data. */
    void assertParity(ProviderOnboardingResponse r) {
        for (ServiceProgress s : r.services()) {
            var a = assignmentRepository.findById(s.assignmentId()).orElseThrow();
            assertThat(s.documentsCompleted()).as("documents %s", s.assignmentId()).isEqualTo(approvals.documentsComplete(a));
            assertThat(s.skillsCompleted()).as("skills").isEqualTo(approvals.skillsComplete(a));
            assertThat(s.certificatesCompleted()).as("certificates").isEqualTo(approvals.certificatesComplete(a));
            assertThat(s.educationCompleted()).as("education").isEqualTo(approvals.educationComplete(a));
            assertThat(s.availabilityCompleted()).as("availability").isEqualTo(approvals.availabilityComplete(a));
            assertThat(s.serviceAreasCompleted()).as("areas").isEqualTo(approvals.serviceAreasComplete(a));
            assertThat(s.optionsCompleted()).as("options").isEqualTo(approvals.optionsComplete(a));
            assertThat(s.customRequirementsCompleted()).as("fields").isEqualTo(approvals.customRequirementsComplete(a));
        }
    }

    // ------------------------------------------------------------------ Ride catalog used by most scenarios
    ServiceProviderType ride;
    ServiceOption normalRide;
    ServiceCustomField vehicleType, experience;

    void rideCatalog() {
        ride = service("Ride", t -> {});
        normalRide = option("NORMAL_RIDE", ride, Set.of("PROVIDER_TO_CUSTOMER"));
        vehicleType = field(ride, normalRide, "VEHICLE_TYPE", "TEXT", true, true, f -> {});
        experience = field(ride, normalRide, "RIDE_EXPERIENCE", "NUMBER", true, true, f -> {});
        requireDocument(ride, nic, null, true, true);
        requireDocument(ride, licence, normalRide, true, true);
    }

    /** Everything submitted and approved for Normal Ride. */
    ServiceProviderTypeAssignment completeRide(ServiceProvider p, String optionVerification) {
        var a = register(p, ride);
        anyDay(a);
        select(a, normalRide, optionVerification);
        answer(a, vehicleType, "\"CAR\"", "APPROVED");
        answer(a, experience, "5", "APPROVED");
        upload(p, nic, "APPROVED", null);
        upload(p, licence, "APPROVED", LocalDate.now().plusYears(2));
        area(a, normalRide, "PROVIDER_TO_CUSTOMER");
        return a;
    }

    // ------------------------------------------------------------------ scenarios A-H
    @Test void a_missingRequiredField() {
        rideCatalog();
        var p = provider();
        var a = completeRide(p, "PENDING");
        em.flush();
        em.createQuery("delete from ProviderCustomFieldSubmission s where s.fieldId = :f").setParameter("f", experience.getFieldId()).executeUpdate();
        var r = read(p);
        var s = service(r, a.getAssignmentId());
        var o = opt(s, normalRide);
        assertThat(o.setupState()).isEqualTo("INCOMPLETE");
        assertThat(item(o.outstanding(), "FIELDS", "MISSING").fieldIds()).containsExactly(experience.getFieldId());
        assertThat(o.outstanding()).hasSize(1);
        assertThat(o.actions()).containsExactly("CONTINUE_SETUP");
        assertThat(s.setupState()).isEqualTo("INCOMPLETE");
        assertThat(s.commonOutstanding()).isEmpty();
        assertParity(r);
    }

    @Test void b_missingServiceLocationsOnly() {
        rideCatalog();
        var p = provider();
        var a = completeRide(p, "PENDING");
        em.flush();
        em.createQuery("delete from ServiceProviderServiceArea").executeUpdate();
        var r = read(p);
        var o = opt(service(r, a.getAssignmentId()), normalRide);
        assertThat(o.setupState()).isEqualTo("INCOMPLETE");
        assertThat(o.outstanding()).singleElement().satisfies(i -> {
            assertThat(i.category()).isEqualTo("SERVICE_AREAS");
            assertThat(i.deliveryModes()).containsExactly("PROVIDER_TO_CUSTOMER");
            assertThat(i.fieldIds()).isNull();
        });
        assertThat(service(r, a.getAssignmentId()).serviceAreasCompleted()).isFalse();
        assertParity(r);
    }

    @Test void c_missingAvailability() {
        rideCatalog();
        var p = provider();
        var a = completeRide(p, "PENDING");
        a.setAvailableAnyDay(false); a.setAvailableAnyTime(false);
        var r = read(p);
        var o = opt(service(r, a.getAssignmentId()), normalRide);
        assertThat(item(o.outstanding(), "AVAILABILITY", "MISSING").scope()).isEqualTo("OPTION");
        assertThat(o.setupState()).isEqualTo("INCOMPLETE");
        assertParity(r);
    }

    @Test void d_allSubmittedDocumentsAwaitingReview() {
        rideCatalog();
        var p = provider();
        var a = completeRide(p, "PENDING");
        em.flush();
        em.createQuery("update ServiceProviderDocument d set d.verificationStatus = 'PENDING'").executeUpdate();
        var r = read(p);
        var s = service(r, a.getAssignmentId());
        var o = opt(s, normalRide);
        assertThat(o.setupState()).isEqualTo("IN_REVIEW");
        assertThat(item(s.commonOutstanding(), "DOCUMENTS", "SUBMITTED").documentTypeIds()).containsExactly(nic.getDocumentTypeId());
        assertThat(item(o.outstanding(), "DOCUMENTS", "SUBMITTED").documentTypeIds()).containsExactly(licence.getDocumentTypeId());
        assertThat(o.actions()).containsExactly("VIEW_STATUS", "EDIT");
        assertThat(s.documentsCompleted()).isFalse();
        assertParity(r);
    }

    @Test void e_rejectedInformation() {
        rideCatalog();
        var p = provider();
        var a = completeRide(p, "PENDING");
        em.flush();
        em.createQuery("update ProviderCustomFieldSubmission s set s.verificationStatus = 'REJECTED' where s.fieldId = :f")
                .setParameter("f", vehicleType.getFieldId()).executeUpdate();
        var r = read(p);
        var o = opt(service(r, a.getAssignmentId()), normalRide);
        assertThat(o.setupState()).isEqualTo("NEEDS_CORRECTION");
        var rejected = item(o.outstanding(), "FIELDS", "REJECTED");
        assertThat(rejected.fieldIds()).containsExactly(vehicleType.getFieldId());
        assertThat(rejected.submissionIds()).hasSize(1);
        assertThat(o.actions()).containsExactly("CORRECT");
        assertParity(r);
    }

    @Test void f_approvedRegistration() {
        rideCatalog();
        var p = provider();
        var a = completeRide(p, "APPROVED");
        a.setVerificationStatus("APPROVED");
        var r = read(p);
        var s = service(r, a.getAssignmentId());
        var o = opt(s, normalRide);
        assertThat(s.setupState()).isEqualTo("COMPLETE");
        assertThat(o.setupState()).isEqualTo("COMPLETE");
        assertThat(o.outstanding()).isEmpty();
        assertThat(o.actions()).containsExactly("MANAGE");
        assertThat(o.registeredUnderAssignmentId()).isNull();
        assertThat(o.configurationServiceTypeId()).isEqualTo(ride.getServiceProviderTypeId());
        assertThat(r.nextStep()).isEqualTo("COMPLETED");
        assertParity(r);
    }

    @Test void g_multipleOptionsDifferentStates() {
        rideCatalog();
        var petRide = option("PET_RIDE", ride, Set.of("PROVIDER_TO_CUSTOMER"));
        var petSize = field(ride, petRide, "PET_SIZE", "TEXT", true, false, f -> {});
        var p = provider();
        var a = completeRide(p, "APPROVED");
        select(a, petRide, "PENDING");
        var r = read(p);
        var s = service(r, a.getAssignmentId());
        assertThat(opt(s, normalRide).setupState()).isEqualTo("COMPLETE");
        var pet = opt(s, petRide);
        assertThat(pet.setupState()).isEqualTo("INCOMPLETE");
        assertThat(item(pet.outstanding(), "FIELDS", "MISSING").fieldIds()).containsExactly(petSize.getFieldId());
        assertThat(item(pet.outstanding(), "SERVICE_AREAS", "MISSING").deliveryModes()).containsExactly("PROVIDER_TO_CUSTOMER");
        assertThat(s.setupState()).isEqualTo("INCOMPLETE");
        assertThat(opt(s, normalRide).actions()).containsExactly("MANAGE");
        assertParity(r);
    }

    @Test void h_sharedOptionAppearsOnceUnderItsHoldingAssignment() {
        rideCatalog();
        var caregiver = service("Caregiver", t -> {});
        // Care Ride is configured by Ride and also offered under Caregiver.
        var careRide = option("CARE_RIDE", ride, Set.of("PROVIDER_TO_CUSTOMER"), caregiver);
        var careVehicle = field(ride, careRide, "CARE_VEHICLE", "TEXT", true, true, f -> {});
        var p = provider();
        var rideAssignment = completeRide(p, "PENDING");
        var careAssignment = register(p, caregiver);
        anyDay(careAssignment);
        select(careAssignment, careRide, "PENDING");
        area(careAssignment, careRide, "PROVIDER_TO_CUSTOMER");
        answer(careAssignment, careVehicle, "\"VAN\"", "PENDING");
        var r = read(p);
        var held = opt(service(r, careAssignment.getAssignmentId()), careRide);
        assertThat(held.assignmentId()).isEqualTo(careAssignment.getAssignmentId());
        assertThat(held.registeredUnderAssignmentId()).isEqualTo(careAssignment.getAssignmentId());
        assertThat(held.configurationServiceTypeId()).isEqualTo(ride.getServiceProviderTypeId());
        assertThat(held.linkedServiceTypeIds()).containsExactlyInAnyOrder(ride.getServiceProviderTypeId(), caregiver.getServiceProviderTypeId());
        assertThat(held.setupState()).isEqualTo("IN_REVIEW");
        assertThat(item(held.outstanding(), "FIELDS", "SUBMITTED").fieldIds()).containsExactly(careVehicle.getFieldId());
        assertThat(service(r, rideAssignment.getAssignmentId()).options()).extracting(OptionProgress::optionId)
                .containsExactly(normalRide.getOptionId());
        assertParity(r);
    }

    // ------------------------------------------------------------------ further cases
    @Test void missingAndRejectedAreBothKept() {
        rideCatalog();
        var p = provider();
        var a = completeRide(p, "PENDING");
        em.flush();
        em.createQuery("delete from ProviderCustomFieldSubmission s where s.fieldId = :f").setParameter("f", experience.getFieldId()).executeUpdate();
        em.createQuery("update ServiceProviderDocument d set d.verificationStatus = 'REJECTED' where d.documentTypeId = :t")
                .setParameter("t", licence.getDocumentTypeId()).executeUpdate();
        var o = opt(service(read(p), a.getAssignmentId()), normalRide);
        assertThat(o.setupState()).isEqualTo("INCOMPLETE");
        assertThat(o.outstanding()).extracting(Outstanding::category, Outstanding::state)
                .containsExactlyInAnyOrder(tuple("DOCUMENTS", "REJECTED"), tuple("FIELDS", "MISSING"));
    }

    @Test void approvedOptionWithNewlyRequiredFieldStaysApproved() {
        rideCatalog();
        var p = provider();
        var a = completeRide(p, "APPROVED");
        var added = field(ride, normalRide, "SEAT_COUNT", "NUMBER", true, false, f -> {});
        var r = read(p);
        var o = opt(service(r, a.getAssignmentId()), normalRide);
        assertThat(o.verificationStatus()).isEqualTo("APPROVED");
        assertThat(o.setupState()).isEqualTo("INCOMPLETE");
        assertThat(item(o.outstanding(), "FIELDS", "MISSING").fieldIds()).containsExactly(added.getFieldId());
        assertThat(o.actions()).containsExactly("CONTINUE_SETUP", "MANAGE");
        assertParity(r);
    }

    @Test void approvedOptionWithExpiredEvidence() {
        rideCatalog();
        var p = provider();
        var a = completeRide(p, "APPROVED");
        em.flush();
        em.createQuery("update ServiceProviderDocument d set d.expiryDate = :d where d.documentTypeId = :t")
                .setParameter("d", LocalDate.now().minusDays(3)).setParameter("t", licence.getDocumentTypeId()).executeUpdate();
        var r = read(p);
        var o = opt(service(r, a.getAssignmentId()), normalRide);
        assertThat(o.setupState()).isEqualTo("INCOMPLETE");
        assertThat(item(o.outstanding(), "DOCUMENTS", "EXPIRED").documentIds()).hasSize(1);
        assertThat(service(r, a.getAssignmentId()).documentsCompleted()).isFalse();
        assertParity(r);
    }

    @Test void completeSetupWithPendingOptionApproval() {
        rideCatalog();
        var p = provider();
        var a = completeRide(p, "PENDING");
        var r = read(p);
        var s = service(r, a.getAssignmentId());
        var o = opt(s, normalRide);
        assertThat(o.setupState()).isEqualTo("COMPLETE");
        assertThat(o.adminStatus()).isEqualTo("PENDING");
        assertThat(o.actions()).containsExactly("VIEW_STATUS", "EDIT");
        assertThat(s.optionsCompleted()).isFalse();
        assertThat(r.nextStep()).isEqualTo("COMPLETE_SERVICE_REQUIREMENTS");
        assertParity(r);
    }

    @Test void commonRequirementAffectsEveryOption() {
        rideCatalog();
        var petRide = option("PET_RIDE", ride, Set.of("PROVIDER_TO_CUSTOMER"));
        var p = provider();
        var a = completeRide(p, "APPROVED");
        select(a, petRide, "APPROVED");
        area(a, petRide, "PROVIDER_TO_CUSTOMER");
        var gender = field(ride, null, "DRIVER_NOTE", "TEXT", true, false, f -> {});
        var r = read(p);
        var s = service(r, a.getAssignmentId());
        assertThat(item(s.commonOutstanding(), "FIELDS", "MISSING").fieldIds()).containsExactly(gender.getFieldId());
        assertThat(s.options()).allSatisfy(o -> {
            assertThat(o.setupState()).isEqualTo("INCOMPLETE");
            assertThat(o.outstanding()).isEmpty();
        });
        assertParity(r);
    }

    @Test void conditionalRequirementFollowsTheAnswer() {
        rideCatalog();
        var p = provider();
        var a = completeRide(p, "PENDING");
        var firstAid = field(ride, normalRide, "FIRST_AID", "BOOLEAN", false, false, f -> {});
        var certificate = field(ride, normalRide, "FIRST_AID_CERT", "TEXT", true, false,
                f -> f.setConditionJson("{\"fieldCode\":\"FIRST_AID\",\"operator\":\"EQUALS\",\"value\":true}"));
        var answer = answer(a, firstAid, "false", "APPROVED");
        var r = read(p);
        assertThat(opt(service(r, a.getAssignmentId()), normalRide).setupState()).isEqualTo("COMPLETE");
        assertParity(r);
        answer = em.find(ProviderCustomFieldSubmission.class, answer.getSubmissionId());
        answer.setValueJson("true");
        r = read(p);
        assertThat(item(opt(service(r, a.getAssignmentId()), normalRide).outstanding(), "FIELDS", "MISSING").fieldIds())
                .containsExactly(certificate.getFieldId());
        assertParity(r);
    }

    @Test void onlineOnlyAndAvailabilityDisabledNeedNothingMore() {
        var tutoring = service("Tutoring", t -> t.setAvailabilityEnabled(false));
        var online = option("ONLINE_CLASS", tutoring, Set.of("ONLINE"));
        var p = provider();
        var a = register(p, tutoring);
        select(a, online, "PENDING");
        var r = read(p);
        var o = opt(service(r, a.getAssignmentId()), online);
        assertThat(o.outstanding()).isEmpty();
        assertThat(o.setupState()).isEqualTo("COMPLETE");
        assertParity(r);
    }

    @Test void reusedAndProfileValuesCount() {
        var caregiver = service("Caregiver", t -> {});
        var hospital = option("HOSPITAL", caregiver, Set.of("ONLINE"));
        var gender = field(caregiver, null, "GENDER", "SELECT", true, false, f -> {
            f.setValueSource("PROVIDER_PROFILE"); f.setProfileField("gender"); f.setOptionsJson("[\"MALE\",\"FEMALE\"]");
        });
        var languages = field(caregiver, hospital, "LANGUAGES", "TEXT", true, true, f -> f.setReuseScope("PROVIDER"));
        var tutoring = service("Tutoring", t -> {});
        var online = option("ONLINE_CLASS", tutoring, Set.of("ONLINE"));
        var tutorLanguages = field(tutoring, online, "LANGUAGES", "TEXT", true, true, f -> f.setReuseScope("PROVIDER"));
        var p = provider();
        var first = register(p, caregiver); anyDay(first); select(first, hospital, "PENDING");
        answer(first, languages, "\"EN\"", "APPROVED");
        var second = register(p, tutoring); anyDay(second); select(second, online, "PENDING");
        var r = read(p);
        assertThat(service(r, first.getAssignmentId()).setupState()).isEqualTo("COMPLETE");
        assertThat(service(r, second.getAssignmentId()).setupState()).as("approved answer reused across services").isEqualTo("COMPLETE");
        assertParity(r);
        em.createQuery("update ServiceProvider p set p.gender = null").executeUpdate();
        r = read(p);
        assertThat(item(service(r, first.getAssignmentId()).commonOutstanding(), "FIELDS", "MISSING").fieldIds())
                .containsExactly(gender.getFieldId());
        assertThat(tutorLanguages.getFieldId()).isNotNull();
        assertParity(r);
    }

    @Test void zeroMinimumAllowsAnOptionlessRegistration() {
        var flexible = service("Flexible", t -> { t.setMinimumOptionSelections(0); t.setAvailabilityEnabled(false); });
        var p = provider();
        var a = register(p, flexible);
        var r = read(p);
        var s = service(r, a.getAssignmentId());
        assertThat(s.options()).isEmpty();
        assertThat(s.setupState()).isEqualTo("COMPLETE");
        assertThat(s.optionsCompleted()).isTrue();
        assertParity(r);
    }

    @Test void optionlessRegistrationWithRequiredOptionsShowsTheSelectionGap() {
        rideCatalog();
        var p = provider();
        var a = register(p, ride);
        var r = read(p);
        var s = service(r, a.getAssignmentId());
        var selection = item(s.commonOutstanding(), "OPTION_SELECTION", "MISSING");
        assertThat(selection.minimumSelections()).isEqualTo(1);
        assertThat(selection.selectedCount()).isZero();
        assertThat(item(s.commonOutstanding(), "AVAILABILITY", "MISSING").scope()).isEqualTo("COMMON");
        assertThat(s.setupState()).isEqualTo("INCOMPLETE");
        assertParity(r);
    }

    @Test void invalidConditionMetadataDoesNotBreakTheRead() {
        rideCatalog();
        var p = provider();
        var a = completeRide(p, "PENDING");
        field(ride, normalRide, "BROKEN", "TEXT", true, false, f -> f.setConditionJson("{not json"));
        var r = read(p);
        assertThat(opt(service(r, a.getAssignmentId()), normalRide).setupState()).isEqualTo("COMPLETE");
        assertParity(r);
    }

    @Test void anotherProvidersDataIsNeverUsed() {
        rideCatalog();
        var other = provider();
        completeRide(other, "APPROVED");
        var p = provider();
        var a = register(p, ride);
        select(a, normalRide, "PENDING");
        var r = read(p);
        assertThat(r.services()).extracting(ServiceProgress::assignmentId).containsExactly(a.getAssignmentId());
        var o = opt(service(r, a.getAssignmentId()), normalRide);
        assertThat(item(o.outstanding(), "FIELDS", "MISSING").fieldIds()).containsExactly(vehicleType.getFieldId(), experience.getFieldId());
        assertThat(item(service(r, a.getAssignmentId()).commonOutstanding(), "DOCUMENTS", "MISSING").documentIds()).isEmpty();
        assertParity(r);
    }

    // ------------------------------------------------------------------ query counts
    long queries(Runnable work) {
        em.flush(); em.clear();
        var stats = emf.unwrap(SessionFactory.class).getStatistics();
        stats.clear();
        work.run();
        return stats.getPrepareStatementCount();
    }

    /** Median of 15 timed runs after 5 warm-up runs, each with an empty persistence context. */
    long medianMicros(Runnable work) {
        long[] samples = new long[15];
        for (int i = 0; i < 20; i++) {
            em.flush(); em.clear();
            long start = System.nanoTime();
            work.run();
            if (i >= 5) samples[i - 5] = (System.nanoTime() - start) / 1000;
        }
        Arrays.sort(samples);
        return samples[7];
    }

    /** The original read: the same eight per-assignment checks the old ProviderOnboardingService made. */
    void legacyRead(ServiceProvider p) {
        for (var a : assignmentRepository.findAllByServiceProviderId(p.getServiceProviderId())) {
            approvals.documentsComplete(a); approvals.skillsComplete(a); approvals.certificatesComplete(a);
            approvals.educationComplete(a); approvals.availabilityComplete(a); approvals.serviceAreasComplete(a);
            approvals.optionsComplete(a); approvals.customRequirementsComplete(a);
        }
    }

    ServiceProvider providerWith(int services, int optionsEach) {
        var p = provider();
        for (int s = 0; s < services; s++) {
            var type = service("Service " + s, t -> {});
            requireDocument(type, nic, null, true, true);
            var a = register(p, type);
            anyDay(a);
            for (int o = 0; o < optionsEach; o++) {
                var option = option("S" + s + "O" + o, type, Set.of("PROVIDER_TO_CUSTOMER"));
                var f = field(type, option, "F" + s + "_" + o, "TEXT", true, true, x -> {});
                requireDocument(type, licence, option, true, true);
                select(a, option, "PENDING");
                answer(a, f, "\"x\"", "PENDING");
                area(a, option, "PROVIDER_TO_CUSTOMER");
            }
        }
        upload(p, nic, "APPROVED", null);
        return p;
    }

    @Test void queryCountIsBoundedAndPrinted() {
        var small = providerWith(1, 1);
        var medium = providerWith(3, 2);
        var large = providerWith(6, 5);
        Map<String, long[]> results = new LinkedHashMap<>();
        for (var entry : Map.of("1 service x 1 option", small, "3 services x 2 options", medium,
                "6 services x 5 options", large).entrySet()) {
            ServiceProvider p = entry.getValue();
            long before = queries(() -> legacyRead(p));
            long after = queries(() -> onboarding.get(p.getUserId()));
            long beforeMicros = medianMicros(() -> legacyRead(p));
            long afterMicros = medianMicros(() -> onboarding.get(p.getUserId()));
            int bytes;
            try { bytes = new ObjectMapper().writeValueAsBytes(onboarding.get(p.getUserId())).length; }
            catch (Exception e) { throw new IllegalStateException(e); }
            results.put(entry.getKey(), new long[]{before, after, beforeMicros, afterMicros, bytes});
        }
        results.forEach((k, v) -> System.out.printf(
                "COMPLETION_QUERIES %-24s before=%d after=%d medianBeforeMs=%.2f medianAfterMs=%.2f responseBytes=%d%n",
                k, v[0], v[1], v[2] / 1000.0, v[3] / 1000.0, v[4]));
        long smallAfter = results.get("1 service x 1 option")[1];
        assertThat(results.get("6 services x 5 options")[1]).as("does not grow with options")
                .isLessThanOrEqualTo(smallAfter + 6);
    }
}
