package com.jobhub.service.provider;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import com.jobhub.dto.provider.*;
import com.jobhub.dto.provider.RegistrationSubmissionApi.*;
import com.jobhub.entity.provider.*;
import com.jobhub.exception.InvalidFieldsException;
import com.jobhub.repository.provider.*;
import com.jobhub.service.upload.S3PrivateDocumentService;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import static com.jobhub.service.provider.RegistrationSubmissionStore.error;

@Service @RequiredArgsConstructor
public class RegistrationSubmissionService {
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.jobhub.service.engagement.BusinessNotices notices;
    private final RegistrationSubmissionStore store;
    private final PlatformTransactionManager transactions;
    private final EntityManager em;
    private final ObjectMapper mapper;
    private final ProviderProfileService profiles;
    private final ServiceProviderRepository providers;
    private final ServiceProviderTypeAssignmentRepository assignments;
    private final ProviderServiceOptionRepository providerOptions;
    private final ServiceOptionRepository catalog;
    private final ServiceProviderTypeRepository types;
    private final ServiceCustomFieldRepository fields;
    private final ProviderCustomFieldSubmissionRepository answers;
    private final ServiceProviderDocumentRepository documents;
    private final DocumentTypeRepository documentTypes;
    private final ServiceProviderMarketRepository providerMarkets;
    private final com.jobhub.repository.market.MarketRepository markets;
    private final ServiceTypeDocumentRequirementRepository documentRequirements;
    private final ProviderTypeService typeService;
    private final ServiceOptionService optionService;
    private final ProviderDocumentService documentService;
    private final ProviderQualificationService qualifications;
    private final ProviderAvailabilityService availability;
    private final ProviderOptionAvailabilityService optionAvailability;
    private final ServiceCustomFieldService customFields;
    private final ProviderOnboardingService onboarding;
    private final ProviderServiceApprovalService approvals;
    private final S3PrivateDocumentService storage;

    @Value("${registration.session-hours:24}") private long sessionHours = 24;
    @Value("${registration.max-upload-bytes:10485760}") private long maxUploadBytes = 10485760;
    @Value("${registration.max-session-files:100}") private int maxSessionFiles = 100;
    @Value("${registration.max-session-bytes:104857600}") private long maxSessionBytes = 104857600;
    @Value("${registration.max-open-sessions:10}") private int maxOpenSessions = 10;
    private static final Map<String,String> EXT = Map.of("application/pdf","pdf","image/jpeg","jpg","image/png","png","image/webp","webp");

    private <T> T tx(Supplier<T> action) {
        var template = new TransactionTemplate(transactions);
        template.setIsolationLevel(TransactionDefinition.ISOLATION_SERIALIZABLE);
        for(int attempt=0;attempt<3;attempt++) {
            try { return template.execute(status -> action.get()); }
            catch(org.springframework.dao.ConcurrencyFailureException contention) {
                if(attempt==2) throw error(HttpStatus.SERVICE_UNAVAILABLE,"REGISTRATION_RETRYABLE","Concurrent update; read the receipt and retry the same submission");
            }
        }
        throw new IllegalStateException("Unreachable transaction retry");
    }
    public Session begin(long userId, String key, Begin input) {
        validToken(key,"Idempotency-Key");
        var ids = new TreeSet<>(input.optionIds());
        if (ids.size()!=input.optionIds().size()) invalid("optionIds","Duplicate selected option");
        String beginHash = hash(mapper.valueToTree(new Begin(input.serviceId(),List.copyOf(ids),input.resumeLegacy())));
        return tx(() -> {
            var provider = lockProvider(userId);
            String existing = store.existing(userId,key,beginHash);
            if (existing!=null) return view(store.owned(userId,existing,false));
            if(store.openSessions(userId)>=maxOpenSessions) throw error(HttpStatus.TOO_MANY_REQUESTS,"SUBMISSION_SESSION_LIMIT","Too many open registration sessions; resume an existing session or wait for expiry");
            eligible(input.serviceId(),ids);
            var a = assignments.findByServiceProviderIdAndServiceProviderTypeId(provider.getServiceProviderId(),input.serviceId()).orElse(null);
            if(a!=null) RegistrationEditGuard.requireAssignmentEditable(a);
            for(Long optionId:ids) providerOptions.findByProviderIdAndOptionId(provider.getServiceProviderId(),optionId).ifPresent(o -> {
                if (!input.resumeLegacy() || a==null || !a.getAssignmentId().equals(o.getAssignmentId()) || "APPROVED".equals(o.getVerificationStatus()))
                    throw error(HttpStatus.CONFLICT,"OPTION_ALREADY_REGISTERED","Option "+optionId+" is already registered under assignment "+o.getAssignmentId());
                RegistrationEditGuard.requireOptionsEditable(a,List.of(o));
            });
            var row = new RegistrationSubmissionStore.Session(UUID.randomUUID().toString(),userId,input.serviceId(),json(ids),input.resumeLegacy(),
                    revision(provider,input.serviceId(),ids),"OPEN",null,null,Instant.now().plus(Duration.ofHours(sessionHours)));
            store.create(row,key,beginHash);
            return view(row);
        });
    }
    public Session get(long userId, String id) { return tx(() -> view(store.owned(userId,id,false))); }
    public Session byKey(long userId, String key) {
        validToken(key,"Idempotency-Key");
        // Resolve key without needing the original selection; never query another provider's receipts.
        return tx(() -> view(store.owned(userId, storeId(userId,key),false)));
    }
    private String storeId(long userId,String key) { return store.idForKey(userId,key); }

    public Upload upload(long userId, String id, String clientFileId, MultipartFile file) {
        validToken(clientFileId,"clientFileId");
        String type = file.getContentType()==null ? "" : file.getContentType().toLowerCase(Locale.ROOT);
        if(!EXT.containsKey(type)) invalid("file","Only PDF, JPEG, PNG and WebP are supported");
        if(file.isEmpty() || file.getSize()>maxUploadBytes) throw error(HttpStatus.PAYLOAD_TOO_LARGE,"FILE_TOO_LARGE","Upload exceeds the configured limit or is empty");
        byte[] bytes;
        try { bytes = file.getBytes(); } catch(IOException e) { throw error(HttpStatus.BAD_REQUEST,"FILE_UNREADABLE","Unable to read uploaded bytes"); }
        validateMagic(type,bytes);
        String contentHash = digest(bytes);
        // Reserve durably BEFORE the object write. A crash cannot leave an untracked object.
        var reserved = tx(() -> {
            var s=store.owned(userId,id,true); requireOpen(s);
            var prior=store.files(id);
            if(prior.size()>=maxSessionFiles && !store.hasClientFile(id,clientFileId)) invalid("file","Session upload count limit exceeded");
            if(!store.hasClientFile(id,clientFileId) && prior.stream().mapToLong(RegistrationSubmissionStore.File::size).sum()+file.getSize()>maxSessionBytes)
                invalid("file","Session total upload size limit exceeded");
            String uploadId=UUID.randomUUID().toString();
            return store.reserve(id,clientFileId,new RegistrationSubmissionStore.File(uploadId,
                    "providers/"+userId+"/documents/registration/"+id+"/"+uploadId+"."+EXT.get(type),type,file.getSize(),contentHash,"RESERVED"));
        });
        return tx(() -> {
            var s=store.owned(userId,id,true); requireOpen(s);
            var current=store.files(id).stream().filter(f -> f.id().equals(reserved.id())).findFirst().orElseThrow();
            if(!"READY".equals(current.state())) {
                try { storage.uploadRegistrationObject(current.key(),file); }
                catch(software.amazon.awssdk.core.exception.SdkException unavailable) {
                    throw error(HttpStatus.SERVICE_UNAVAILABLE,"UPLOAD_RETRYABLE","Storage is unavailable; retry the same clientFileId and bytes");
                }
                store.fileState(current.id(),"READY");
            }
            return new Upload(current.id(),current.key(),current.type(),current.size(),s.expiresAt());
        });
    }

    public Receipt submit(long userId, String id, Submit input) {
        validateLimits(input.registration());
        ObjectNode payloadNode=mapper.valueToTree(input);
        if(input.optionSchedules()==null || input.optionSchedules().isEmpty()) payloadNode.remove("optionSchedules");
        String payloadHash=hash(payloadNode);
        return tx(() -> {
            var s=store.owned(userId,id,true);
            if("SUBMITTED".equals(s.state())) {
                if(!payloadHash.equals(s.payloadHash())) throw error(HttpStatus.CONFLICT,"IDEMPOTENCY_CONFLICT","Submission already committed with another payload");
                return read(s.receipt(),Receipt.class);
            }
            requireOpen(s);
            var provider=lockProvider(userId);
            var ids=optionIds(s);
            if(!s.revision().equals(input.configurationRevision()) || !s.revision().equals(revision(provider,s.serviceId(),ids)))
                throw error(HttpStatus.PRECONDITION_FAILED,"REGISTRATION_CHANGED","Configuration or shared provider data changed; start a new session and review again");
            var in=input.registration();
            if(!Objects.equals(s.serviceId(),in.service().providerTypeId()) || !ids.equals(new TreeSet<>(in.options().optionIds()))
                    || ids.size()!=in.options().optionIds().size()) invalid("options.optionIds","Payload must match the session selection");
            eligible(s.serviceId(),ids);
            var schedules=new HashMap<Long,OptionSchedule>();
            if(input.optionSchedules()!=null && !input.optionSchedules().isEmpty()) {
                if(input.optionSchedules().size()>100 || in.availability()!=null || !in.unavailableDates().isEmpty())
                    invalid("optionSchedules","Use either common availability/dates or optionSchedules, never both");
                for(var schedule:input.optionSchedules()) {
                    if(schedule==null || schedule.optionId()==null || schedule.availability()==null || schedule.unavailableDates()==null
                            || schedule.unavailableDates().size()>366 || schedule.availability().weeklySlots()==null
                            || schedule.availability().weeklySlots().size()>100 || schedules.putIfAbsent(schedule.optionId(),schedule)!=null)
                        invalid("optionSchedules","Invalid or duplicate option schedule");
                }
                if(!schedules.keySet().equals(ids)) invalid("optionSchedules","Provide exactly one schedule for every selected option");
            }
            var usedFiles=validateFiles(userId,s,in);
            var receipt=apply(userId,provider,s,in,ids,schedules);
            em.flush();
            usedFiles.forEach(f -> store.fileState(f.id(),"COMMITTED"));
            store.commit(id,payloadHash,json(receipt));
            if(notices!=null)notices.provider(userId,"SERVICE_APPLICATION_SUBMITTED","SERVICE_ASSIGNMENT",receipt.assignmentId(),"submission:"+id,Map.of("assignmentId",receipt.assignmentId().toString(),"optionIds",json(receipt.optionIds())));
            return receipt;
        });
    }

    private void validateLimits(ProviderServiceRegistrationRequest in) {
        if(in.documents().size()>100 || in.certificates().size()>100 || in.education().size()>100
                || in.options().optionIds().size()>100 || in.serviceAreas().size()>300
                || in.requirements().submissions().size()>500 || in.unavailableDates().size()>366
                || in.availability()!=null && in.availability().weeklySlots().size()>100
                || in.serviceAreas().stream().anyMatch(g -> g.locations().size()>100))
            invalid("registration","Registration collection limit exceeded");
        if(in.languages().languages().stream().anyMatch(Objects::isNull)) invalid("languages","Language cannot be null");
    }

    private Receipt apply(long userId, ServiceProvider provider, RegistrationSubmissionStore.Session session,
                          ProviderServiceRegistrationRequest in, Set<Long> ids, Map<Long,OptionSchedule> schedules) {
        String previousProviderVerification=provider.getVerificationStatus();
        LocalDate today=LocalDate.now(providerZone(provider.getServiceProviderId()));
        for(var d:in.documents()) if(d.expiryDate()!=null && d.expiryDate().isBefore(today)) invalid("documents.type["+d.documentTypeId()+"].expiryDate","Expired evidence cannot be submitted");
        for(int index=0;index<in.certificates().size();index++) {
            var c=in.certificates().get(index);
            if(c.expiryDate()!=null && c.expiryDate().isBefore(today)) invalid("certificates["+index+"].expiryDate","Expired evidence cannot be submitted");
        }
        var existing=assignments.findByServiceProviderIdAndServiceProviderTypeId(provider.getServiceProviderId(),session.serviceId()).orElse(null);
        List<ProviderServiceOption> prior=existing==null ? List.of() : providerOptions.findAllByAssignmentId(existing.getAssignmentId());
        Set<Long> siblings=prior.stream().map(ProviderServiceOption::getOptionId).filter(o -> !ids.contains(o)).collect(Collectors.toSet());
        if(existing!=null) RegistrationEditGuard.requireAssignmentEditable(existing);
        for(Long id:ids) providerOptions.findByProviderIdAndOptionId(provider.getServiceProviderId(),id).ifPresent(o -> {
            if(!session.resume() || existing==null || !existing.getAssignmentId().equals(o.getAssignmentId()) || "APPROVED".equals(o.getVerificationStatus()))
                throw error(HttpStatus.CONFLICT,"OPTION_ALREADY_REGISTERED","Option is already registered");
            if(store.optionSubmitted(userId,id)) throw error(HttpStatus.CONFLICT,"OPTION_ALREADY_SUBMITTED","This option has an explicit submission already");
        });
        // Initial enrollment must not act as an implicit edit of shared, already persisted evidence.
        var configuredDocuments=new HashSet<Long>();
        documentRequirements.findAllByServiceProviderTypeId(session.serviceId()).stream().filter(r -> r.getOptionId()==null).forEach(r -> configuredDocuments.add(r.getDocumentTypeId()));
        for(Long optionId:ids) {
            var opt=catalog.findById(optionId).orElseThrow();
            documentRequirements.findAllByServiceProviderTypeId(opt.getServiceProviderTypeId()).stream().filter(r -> optionId.equals(r.getOptionId())).forEach(r -> configuredDocuments.add(r.getDocumentTypeId()));
        }
        Set<Long> seenDocuments=new HashSet<>();
        for(var doc:in.documents()) {
            if(!seenDocuments.add(doc.documentTypeId()) || !configuredDocuments.contains(doc.documentTypeId())) invalid("documents","Document types must be applicable and unique");
            if(documents.findByServiceProviderIdAndDocumentTypeId(provider.getServiceProviderId(),doc.documentTypeId()).isPresent())
                throw error(HttpStatus.CONFLICT,"SHARED_DOCUMENT_REPLACEMENT_REQUIRES_REVIEW","Omit existing documents to reuse them; replacement needs the document management lifecycle");
        }
        Long aid=existing==null ? typeService.addAssignment(userId,in.service()).assignmentId() : existing.getAssignmentId();
        if(existing!=null && in.service().experienceYears()!=null && !Objects.equals(existing.getExperienceYears(),in.service().experienceYears()))
            invalid("service.experienceYears","Existing experience is read-only during option enrollment");
        checked("options",() -> optionService.addEnrollmentOptions(userId,aid,ids));
        var selectedRows=providerOptions.findAllByAssignmentId(aid).stream().filter(o -> ids.contains(o.getOptionId())).toList();
        selectedRows.forEach(o -> o.setInitialSubmissionId(session.id()));
        if(existing==null) {
            checked("languages",() -> optionService.replaceLanguages(userId,aid,in.languages()));
        } else {
            if(!in.languages().languages().isEmpty() && !new TreeSet<>(optionService.getLanguages(userId,aid)).equals(new TreeSet<>(in.languages().languages())))
                invalid("languages","Omit existing languages or send the unchanged set");
        }
        checked("skills",() -> qualifications.addEnrollmentSkills(userId,aid,in.skills()));
        for(int i=0;i<in.documents().size();i++) { var d=in.documents().get(i); checked("documents["+i+"]",() -> documentService.addDocument(userId,d)); }
        // New document categories have their own pending review; preserve existing identity verification.
        provider.setVerificationStatus(previousProviderVerification);
        for(int i=0;i<in.certificates().size();i++) { var c=in.certificates().get(i); checked("certificates["+i+"]",() -> qualifications.addCertificate(userId,aid,c)); }
        for(int i=0;i<in.education().size();i++) { var e=in.education().get(i); checked("education["+i+"]",() -> qualifications.addEducation(userId,aid,e)); }
        for(Long option:ids) {
            var schedule=schedules.get(option);
            var weekly=schedule==null?in.availability():schedule.availability();
            var dates=schedule==null?in.unavailableDates():schedule.unavailableDates();
            if(weekly!=null) checked("availability.option["+option+"]",() -> optionAvailability.replaceSchedule(userId,aid,option,weekly));
            for(var date:dates) checked("unavailableDates.option["+option+"]",() -> optionAvailability.addDate(userId,aid,option,date));
        }
        Set<String> groups=new HashSet<>();
        for(var group:in.serviceAreas()) {
            String key=group.optionId()+":"+group.deliveryMode().trim().toUpperCase(Locale.ROOT);
            if(!ids.contains(group.optionId()) || !groups.add(key)) invalid("serviceAreas","Locations must reference selected options without duplicate delivery modes");
            checked("serviceAreas.option["+group.optionId()+"]",() -> availability.replaceServiceAreas(userId,aid,group.optionId(),group.deliveryMode(),group.locations()));
        }
        var ownAnswers=answers.findAllByAssignmentId(aid).stream().collect(Collectors.toMap(ProviderCustomFieldSubmission::getFieldId,a -> a));
        for(var entry:in.requirements().submissions()) {
            var f=fields.findById(entry.fieldId()).orElseThrow(() -> error(HttpStatus.BAD_REQUEST,"FIELD_NOT_FOUND","Unknown field "+entry.fieldId()));
            if(entry.action()!=null && !"SET".equals(entry.action())) invalid("requirements.field["+entry.fieldId()+"]","Initial enrollment supports SET only");
            var old=ownAnswers.get(f.getFieldId());
            if(old!=null && !Objects.equals(read(old.getValueJson(),JsonNode.class),entry.value()))
                invalid("requirements.field["+f.getFieldId()+"]","Existing answers cannot be replaced by enrollment");
            if(old==null && !siblings.isEmpty() && (f.effectiveOptionIds().isEmpty() || f.effectiveOptionIds().stream().anyMatch(siblings::contains)))
                invalid("requirements.field["+f.getFieldId()+"]","Shared changes require a separate reviewed edit");
        }
        checked("requirements",() -> customFields.validateEnrollmentAnswers(userId,aid,in.requirements(),ids));
        checked("requirements",() -> customFields.saveSubmissions(userId,aid,in.requirements()));
        em.flush();
        var completion=onboarding.get(userId);
        var service=completion.services().stream().filter(p -> aid.equals(p.assignmentId())).findFirst().orElseThrow();
        Map<String,String> missing=new LinkedHashMap<>();
        collectMissing("common",service.commonOutstanding(),missing);
        service.options().stream().filter(o -> ids.contains(o.optionId())).forEach(o -> collectMissing("option["+o.optionId()+"]",o.outstanding(),missing));
        if(!missing.isEmpty()) throw new InvalidFieldsException("Complete all applicable requirements before submitting","REGISTRATION_NOT_READY",missing);
        // No notifications are emitted by these domain services. Intermediate recomputations remain uncommitted.
        approvals.refreshProviderApprovals(provider.getServiceProviderId());
        completion=onboarding.get(userId);
        var latest=completion.services().stream().filter(p -> aid.equals(p.assignmentId())).findFirst().orElseThrow();
        List<Long> registered=providerOptions.findAllByAssignmentId(aid).stream().filter(o -> ids.contains(o.getOptionId())).map(ProviderServiceOption::getProviderOptionId).sorted().toList();
        String submittedVerification=selectedRows.stream().allMatch(o -> "APPROVED".equals(o.getVerificationStatus())) ? "APPROVED" : "PENDING";
        return new Receipt(session.id(),"SUBMITTED",Instant.now(),aid,List.copyOf(ids),registered,true,submittedVerification,completion);
    }

    private ZoneId providerZone(Long providerId) {
        return providerMarkets.findByServiceProviderIdAndStatus(providerId,"ACTIVE")
                .flatMap(m -> markets.findById(m.getMarketId())).map(m -> {
                    try { return m.getTimezone()==null?ZoneId.of("Asia/Colombo"):ZoneId.of(m.getTimezone()); }
                    catch(DateTimeException e) { return ZoneId.of("Asia/Colombo"); }
                }).orElse(ZoneId.of("Asia/Colombo"));
    }

    private void collectMissing(String prefix,List<ProviderOnboardingResponse.Outstanding> outstanding,Map<String,String> errors) {
        for(var item:outstanding) if(!"SUBMITTED".equals(item.state())) {
            String suffix=item.fieldIds()!=null && !item.fieldIds().isEmpty() ? ".fields"+item.fieldIds()
                    : item.documentTypeIds()!=null && !item.documentTypeIds().isEmpty() ? ".documentTypes"+item.documentTypeIds() : "";
            errors.put(prefix+"."+item.category()+suffix,item.state());
        }
    }

    private List<RegistrationSubmissionStore.File> validateFiles(long userId,RegistrationSubmissionStore.Session s,ProviderServiceRegistrationRequest in) {
        Set<String> keys=new HashSet<>();
        in.documents().forEach(d -> { if(d.documentKey()!=null) keys.add(d.documentKey()); if(d.parts()!=null) d.parts().forEach(p -> keys.addAll(p.documentKeys())); });
        in.certificates().forEach(c -> keys.add(c.documentKey()));
        in.education().forEach(e -> { if(e.documentKey()!=null) keys.add(e.documentKey()); });
        for(var entry:in.requirements().submissions()) {
            var field=fields.findById(entry.fieldId()).orElseThrow(() -> error(HttpStatus.BAD_REQUEST,"FIELD_NOT_FOUND","Unknown field"));
            if(!field.getFieldType().endsWith("UPLOAD")) continue;
            JsonNode files=entry.value()==null ? null : entry.value().isArray() ? entry.value() : entry.value().get("files");
            if(files==null || !files.isArray()) invalid("requirements.field["+entry.fieldId()+"]","Expected an array of files");
            for(JsonNode file:files) {
                String key=file.isTextual()?file.asText():file.path("key").asText();
                keys.add(key);
                var meta=storage.inspectProviderFile(userId,key);
                String kind=switch(meta.contentType()) { case "application/pdf" -> "PDF"; case "image/jpeg" -> "JPG"; case "image/png" -> "PNG"; case "image/webp" -> "WEBP"; default -> "UNKNOWN"; };
                JsonNode allowed=field.getAllowedFileTypesJson()==null?null:read(field.getAllowedFileTypesJson(),JsonNode.class);
                if("IMAGE_UPLOAD".equals(field.getFieldType()) && "PDF".equals(kind)
                        || allowed!=null && allowed.isArray() && !contains(allowed,kind,meta.contentType())
                        || field.getMaximumFileSizeMb()!=null && meta.size()>field.getMaximumFileSizeMb()*1024L*1024L)
                    invalid("requirements.field["+entry.fieldId()+"]","File type or size does not match the field schema");
            }
        }
        var tracked=store.files(s.id());
        List<RegistrationSubmissionStore.File> result=new ArrayList<>();
        for(String key:keys) {
            var file=tracked.stream().filter(f -> f.key().equals(key)&&"READY".equals(f.state())).findFirst().orElseThrow(() ->
                    error(HttpStatus.BAD_REQUEST,"UPLOAD_NOT_IN_SESSION","New evidence must use a READY upload from this submission"));
            var meta=storage.inspectProviderFile(userId,key);
            if(meta.size()!=file.size() || !meta.contentType().equals(file.type())) invalid("uploads","Stored object does not match the reserved upload");
            result.add(file);
        }
        return result;
    }
    private boolean contains(JsonNode allowed,String kind,String mime) { for(JsonNode n:allowed) if(kind.equals(n.asText())||mime.equals(n.asText())) return true; return false; }

    private void eligible(long serviceId, Set<Long> ids) {
        types.findById(serviceId).filter(t -> "ACTIVE".equals(t.getStatus())).orElseThrow(() -> error(HttpStatus.BAD_REQUEST,"SERVICE_UNAVAILABLE","Service is inactive or missing"));
        for(Long id:ids) catalog.findById(id).filter(o -> o.activeForService(serviceId)).orElseThrow(() -> error(HttpStatus.BAD_REQUEST,"OPTION_UNAVAILABLE","Option "+id+" is unavailable for this service"));
    }
    private ServiceProvider lockProvider(long userId) {
        var p=profiles.findByUserId(userId);
        var locked=providers.lockById(p.getServiceProviderId()).orElseThrow();
        if(!"ACTIVE".equals(locked.getStatus())) throw error(HttpStatus.FORBIDDEN,"PROVIDER_RESTRICTED","Provider is not active");
        return locked;
    }
    private String revision(ServiceProvider provider,long serviceId,Set<Long> ids) {
        // Include authoritative configuration and reusable state, not just a client-supplied version number.
        Map<String,Object> data=new TreeMap<>();
        data.put("provider",provider);
        data.put("services",typeService.listActiveTypes());
        data.put("catalog",optionService.list(serviceId,false));
        data.put("schema",customFields.schema(serviceId,"PROVIDER_REQUIREMENT"));
        data.put("documents",documentService.getProviderDocuments(provider.getUserId()));
        data.put("documentTypes",documentTypes.findAll().stream().sorted(Comparator.comparing(DocumentType::getDocumentTypeId)).toList());
        data.put("requirements",documentRequirements.findAll().stream().sorted(Comparator.comparing(r -> r.getServiceProviderTypeId()+":"+r.getDocumentTypeId()+":"+r.getOptionId())).toList());
        data.put("assignments",typeService.getAssignments(provider.getUserId()));
        for(var a:assignments.findAllByServiceProviderId(provider.getServiceProviderId())) {
            Long id=a.getAssignmentId();
            data.put("skills:"+id,qualifications.getSkills(provider.getUserId(),id));
            data.put("languages:"+id,optionService.getLanguages(provider.getUserId(),id));
            data.put("certificates:"+id,qualifications.getCertificates(provider.getUserId(),id));
            data.put("education:"+id,qualifications.getEducation(provider.getUserId(),id));
            data.put("options:"+id,providerOptions.findAllByAssignmentId(id).stream().sorted(Comparator.comparing(ProviderServiceOption::getProviderOptionId)).toList());
            if(types.findById(a.getServiceProviderTypeId()).map(ServiceProviderType::isAvailabilityEnabled).orElse(false)) {
                data.put("schedule:"+id,availability.getSchedule(provider.getUserId(),id));
                data.put("dates:"+id,availability.getUnavailableDates(provider.getUserId(),id));
                for(var o:providerOptions.findAllByAssignmentId(id)) {
                    data.put("optionSchedule:"+o.getProviderOptionId(),optionAvailability.getSchedule(provider.getUserId(),id,o.getOptionId()));
                    data.put("optionDates:"+o.getProviderOptionId(),optionAvailability.dates(provider.getUserId(),id,o.getOptionId()));
                }
            }
        }
        data.put("answers",answers.findAllByProviderIdOrderByUpdatedAtDesc(provider.getServiceProviderId()));
        data.put("completion",onboarding.get(provider.getUserId()));
        return hash(mapper.valueToTree(data));
    }
    private Session view(RegistrationSubmissionStore.Session s) {
        String state="OPEN".equals(s.state()) && !s.expiresAt().isAfter(Instant.now()) ? "EXPIRED":s.state();
        return new Session(s.id(),state,s.revision(),s.expiresAt(),s.receipt()==null?null:read(s.receipt(),Receipt.class));
    }
    private Set<Long> optionIds(RegistrationSubmissionStore.Session s) {
        Set<Long> ids=new TreeSet<>(); read(s.options(),JsonNode.class).forEach(n -> ids.add(n.asLong())); return ids;
    }
    private void requireOpen(RegistrationSubmissionStore.Session s) {
        if(!s.expiresAt().isAfter(Instant.now()) || "EXPIRED".equals(s.state())) throw error(HttpStatus.GONE,"SUBMISSION_EXPIRED","Start a new submission and re-upload unused files");
        if(!"OPEN".equals(s.state())) throw error(HttpStatus.CONFLICT,"SUBMISSION_CLOSED","Submission is already closed");
    }
    private void checked(String path,Runnable action) {
        try { action.run(); } catch(IllegalArgumentException e) { invalid(path,e.getMessage()); }
    }
    private static void invalid(String path,String message) { throw new InvalidFieldsException("Invalid registration submission","REGISTRATION_INVALID",Map.of(path,message)); }
    private void validToken(String token,String name) { if(token==null || !token.matches("[A-Za-z0-9_-]{8,100}")) invalid(name,"Use 8–100 letters, digits, underscores or hyphens"); }
    private String json(Object value) { try { return mapper.writeValueAsString(value); } catch(Exception e) { throw new IllegalStateException(e); } }
    private <T>T read(String value,Class<T> type) { try { return mapper.readValue(value,type); } catch(Exception e) { throw new IllegalStateException(e); } }
    String hash(JsonNode node) { return digest(json(canonical(node)).getBytes(java.nio.charset.StandardCharsets.UTF_8)); }
    private JsonNode canonical(JsonNode node) {
        if(node.isObject()) { ObjectNode out=mapper.createObjectNode(); var keys=new TreeSet<String>(); node.fieldNames().forEachRemaining(keys::add); keys.forEach(k -> out.set(k,canonical(node.get(k)))); return out; }
        if(node.isArray()) { ArrayNode out=mapper.createArrayNode(); node.forEach(n -> out.add(canonical(n))); return out; }
        return node;
    }
    private String digest(byte[] bytes) { try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); } catch(Exception e) { throw new IllegalStateException(e); } }
    static void validateMagic(String type,byte[] b) {
        boolean valid=switch(type) {
            case "application/pdf" -> b.length>=5 && b[0]=='%'&&b[1]=='P'&&b[2]=='D'&&b[3]=='F'&&b[4]=='-';
            case "image/jpeg" -> b.length>=3 && (b[0]&255)==255 && (b[1]&255)==216 && (b[2]&255)==255;
            case "image/png" -> b.length>=8 && Arrays.equals(Arrays.copyOf(b,8),new byte[]{(byte)137,80,78,71,13,10,26,10});
            case "image/webp" -> b.length>=12 && new String(b,0,4,java.nio.charset.StandardCharsets.US_ASCII).equals("RIFF") && new String(b,8,4,java.nio.charset.StandardCharsets.US_ASCII).equals("WEBP");
            default -> false;
        };
        if(!valid) invalid("file","File signature does not match its content type");
    }

    @Scheduled(fixedDelayString="${registration.cleanup-ms:3600000}")
    public void cleanup() {
        for(var row:store.expired(100)) {
            try { tx(() -> {
                var s=store.owned(((Number)row.get("user_id")).longValue(),(String)row.get("submission_id"),true);
                if(s.expiresAt().isAfter(Instant.now())) return null;
                for(var f:store.files(s.id())) if(!"COMMITTED".equals(f.state()) && !"DELETED".equals(f.state())) {
                    if(store.isReferenced(f.key())) continue;
                    storage.deleteRegistrationObject(f.key());
                    store.fileState(f.id(),"DELETED");
                }
                store.expire(s.id()); return null;
            }); } catch(RuntimeException ex) {
                org.slf4j.LoggerFactory.getLogger(getClass()).warn("Registration cleanup will retry submission {}: {}",row.get("submission_id"),ex.getClass().getSimpleName());
            }
        }
    }
}
