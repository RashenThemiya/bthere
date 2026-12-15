package com.jobhub.service.provider;

import com.fasterxml.jackson.databind.*;
import com.jobhub.service.upload.S3PrivateDocumentService;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.sql.Timestamp;
import java.time.*;
import java.util.*;

/** Policy-controlled erasure, with a conservative hold for every historical booking reference. */
@Service @RequiredArgsConstructor
public class ProviderEvidenceRetentionService {
    private final JdbcTemplate jdbc;
    private final PlatformTransactionManager transactions;
    private final ObjectMapper mapper;
    private final RegistrationSubmissionStore references;
    private final S3PrivateDocumentService storage;
    @Value("${evidence.retention.enabled:false}") private boolean enabled;
    @Value("${evidence.retention.deleted-account-days:365}") private long days=365;

    @Scheduled(fixedDelayString="${evidence.retention.cleanup-ms:86400000}")
    public void cleanup() {
        if(!enabled) return;
        if(days<1) throw new IllegalStateException("Evidence retention must be at least one day");
        var cutoff=Timestamp.from(Instant.now().minus(Duration.ofDays(days)));
        var users=jdbc.queryForList("SELECT user_id FROM `user` WHERE status='DELETED' AND updated_at<? ORDER BY user_id LIMIT 100",Long.class,cutoff);
        for(Long user:users) try { new TransactionTemplate(transactions).execute(status -> { erase(user,cutoff); return null; }); }
        catch(RuntimeException failure) { logRetry(failure); }
        collect();
    }
    private void erase(Long user,Timestamp cutoff) {
        if(jdbc.queryForList("SELECT user_id FROM `user` WHERE user_id=? AND status='DELETED' AND updated_at<? FOR UPDATE",Long.class,user,cutoff).isEmpty()) return;
        var providers=jdbc.queryForList("SELECT service_provider_id FROM service_provider WHERE user_id=? FOR UPDATE",Long.class,user);
        if(providers.isEmpty()) return; Long provider=providers.get(0);
        if(hasBookings(user,provider)) return;
        var directProofs=jdbc.queryForList("SELECT document_url AS file_key FROM service_provider_document WHERE service_provider_id=? UNION ALL SELECT document_key AS file_key FROM provider_professional_certificate WHERE assignment_id IN (SELECT assignment_id FROM service_provider_type_assignment WHERE service_provider_id=?) UNION ALL SELECT document_key AS file_key FROM provider_education_qualification WHERE assignment_id IN (SELECT assignment_id FROM service_provider_type_assignment WHERE service_provider_id=?)",provider,provider,provider);
        directProofs.forEach(row -> validateKey((String)row.get("file_key"),user));
        var keys=new TreeSet<String>();
        scan(jdbc.queryForList("SELECT payload_json,before_json FROM provider_evidence_revision WHERE user_id=?",user),user,keys);
        scan(jdbc.queryForList("SELECT document_url,parts_json FROM service_provider_document WHERE service_provider_id=?",provider),user,keys);
        scan(jdbc.queryForList("SELECT value_json FROM provider_custom_field_submission WHERE assignment_id IN (SELECT assignment_id FROM service_provider_type_assignment WHERE service_provider_id=?)",provider),user,keys);
        scan(jdbc.queryForList("SELECT document_key FROM provider_professional_certificate WHERE assignment_id IN (SELECT assignment_id FROM service_provider_type_assignment WHERE service_provider_id=?)",provider),user,keys);
        scan(jdbc.queryForList("SELECT document_key FROM provider_education_qualification WHERE assignment_id IN (SELECT assignment_id FROM service_provider_type_assignment WHERE service_provider_id=?)",provider),user,keys);
        scan(jdbc.queryForList("SELECT object_key FROM provider_evidence_upload WHERE user_id=? AND state<>'DELETED'",user),user,keys);
        scan(jdbc.queryForList("SELECT u.object_key FROM provider_registration_upload u JOIN provider_registration_submission s ON s.submission_id=u.submission_id WHERE s.user_id=? AND u.state<>'DELETED'",user),user,keys);
        for(String key:keys) jdbc.update("INSERT INTO provider_evidence_gc(object_key,user_id,state,created_at) VALUES (?,?,'PENDING',?) ON DUPLICATE KEY UPDATE object_key=object_key",key,user,Timestamp.from(Instant.now()));
        // Financial/booking records, account tombstones and decision metadata remain. Content erasure is explicit.
        jdbc.update("DELETE FROM provider_custom_field_submission WHERE assignment_id IN (SELECT assignment_id FROM service_provider_type_assignment WHERE service_provider_id=?)",provider);
        jdbc.update("DELETE FROM provider_professional_certificate WHERE assignment_id IN (SELECT assignment_id FROM service_provider_type_assignment WHERE service_provider_id=?)",provider);
        jdbc.update("DELETE FROM provider_education_qualification WHERE assignment_id IN (SELECT assignment_id FROM service_provider_type_assignment WHERE service_provider_id=?)",provider);
        jdbc.update("DELETE FROM service_provider_document WHERE service_provider_id=?",provider);
        jdbc.update("UPDATE provider_evidence_revision SET retained_state=COALESCE(retained_state,state),payload_json='{}',before_json='{}',state='ERASED',review_note=NULL WHERE user_id=?",user);
        jdbc.update("UPDATE provider_evidence_head SET effective_revision_id=NULL WHERE provider_id=?",provider);
        jdbc.update("UPDATE provider_registration_submission SET receipt_json=NULL,state='EXPIRED' WHERE user_id=?",user);
    }
    private boolean hasBookings(Long user,Long provider) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM job j WHERE j.assigned_service_provider_id=? OR j.customer_id IN (SELECT customer_id FROM customer WHERE user_id=?) OR EXISTS (SELECT 1 FROM job_provider_assignment a WHERE a.job_id=j.job_id AND a.service_provider_id=?)",Long.class,provider,user,provider)>0;
    }
    private void collect() {
        for(var row:jdbc.queryForList("SELECT object_key,user_id FROM provider_evidence_gc WHERE state='PENDING' ORDER BY created_at LIMIT 100")) try {
            new TransactionTemplate(transactions).execute(status -> {
                String key=(String)row.get("object_key"); Long user=((Number)row.get("user_id")).longValue();
                var providers=jdbc.queryForList("SELECT service_provider_id FROM service_provider WHERE user_id=? FOR UPDATE",Long.class,user);
                jdbc.queryForList("SELECT object_key FROM provider_evidence_gc WHERE object_key=? FOR UPDATE",String.class,key);
                if(providers.isEmpty() || hasBookings(user,providers.get(0)) || references.isReferenced(key)) return null;
                if(key.contains("/documents/registration/")) storage.deleteRegistrationObject(key); else storage.deleteEvidenceObject(key);
                jdbc.update("UPDATE provider_evidence_gc SET state='DONE',completed_at=? WHERE object_key=?",Timestamp.from(Instant.now()),key);
                jdbc.update("DELETE FROM provider_evidence_upload WHERE object_key=?",key);
                jdbc.update("DELETE FROM provider_registration_upload WHERE object_key=?",key); return null;
            });
        } catch(RuntimeException failure) { logRetry(failure); }
    }
    private void scan(Object value,Long user,Set<String> keys) {
        if(value==null) return;
        if(value instanceof Collection<?> rows) { rows.forEach(row -> scan(row,user,keys)); return; }
        if(value instanceof Map<?,?> row) { row.values().forEach(v -> scan(v,user,keys)); return; }
        if(value instanceof String text) {
            if(text.startsWith("providers/")) { validateKey(text,user); keys.add(text); }
            else if(text.startsWith("s3://")) throw new IllegalStateException("Legacy proof requires a retention inventory review");
            else if(text.startsWith("{") || text.startsWith("[")) try { scan(mapper.readTree(text),user,keys); } catch(Exception malformed) { throw new IllegalStateException("Cannot safely inventory retained evidence",malformed); }
        } else if(value instanceof JsonNode node) {
            if(node.isObject()) {
                for(String field:List.of("documentKey","documentUrl")) if(node.hasNonNull(field)) validateKey(node.get(field).asText(),user);
                if(node.has("documentKeys") && node.get("documentKeys").isArray()) node.get("documentKeys").forEach(key -> validateKey(key.asText(),user));
                if(node.has("files") && node.get("files").isArray()) node.get("files").forEach(file -> validateKey(file.isTextual()?file.asText():file.path("key").asText(),user));
            }
            if(node.isTextual()) scan(node.asText(),user,keys); else if(node.isContainerNode()) node.forEach(n -> scan(n,user,keys));
        }
    }
    private void validateKey(String key,Long user) {
        if(key!=null && !key.isBlank() && (!key.startsWith("providers/"+user+"/documents/") || key.contains("..") || key.length()>512))
            throw new IllegalStateException("Legacy proof requires a retention inventory review");
    }
    private void logRetry(RuntimeException failure) { org.slf4j.LoggerFactory.getLogger(getClass()).warn("Evidence retention will retry: {}",failure.getClass().getSimpleName()); }
}
