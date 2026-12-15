package com.jobhub.service.provider;

import com.jobhub.exception.ApiException;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.*;

/** SQL rows intentionally share the application's JPA transaction and datasource. */
@Component @RequiredArgsConstructor
public class RegistrationSubmissionStore {
    private final JdbcTemplate jdbc;
    public record Session(String id, long userId, long serviceId, String options, boolean resume,
                          String revision, String state, String payloadHash, String receipt, Instant expiresAt) {}
    public record File(String id, String key, String type, long size, String hash, String state) {}

    public Session owned(long userId, String id, boolean lock) {
        var rows = jdbc.query("SELECT * FROM provider_registration_submission WHERE submission_id=? AND user_id=?"
                        + (lock ? " FOR UPDATE" : ""), (r,n) -> new Session(r.getString("submission_id"), r.getLong("user_id"),
                        r.getLong("service_id"), r.getString("option_ids_json"), r.getBoolean("resume_legacy"),
                        r.getString("configuration_revision"), r.getString("state"), r.getString("payload_hash"),
                        r.getString("receipt_json"), r.getTimestamp("expires_at").toInstant()), id, userId);
        if (rows.isEmpty()) throw error(HttpStatus.NOT_FOUND,"SUBMISSION_NOT_FOUND","Submission was not found");
        return rows.get(0);
    }
    public String existing(long userId, String key, String beginHash) {
        var rows = jdbc.queryForList("SELECT submission_id,begin_hash FROM provider_registration_submission WHERE user_id=? AND idempotency_key=?", userId,key);
        if (rows.isEmpty()) return null;
        if (!beginHash.equals(rows.get(0).get("begin_hash")))
            throw error(HttpStatus.CONFLICT,"IDEMPOTENCY_CONFLICT","This key was used for another selection");
        return (String) rows.get(0).get("submission_id");
    }
    public void create(Session s, String key, String beginHash) {
        jdbc.update("INSERT INTO provider_registration_submission (submission_id,user_id,idempotency_key,begin_hash,service_id,option_ids_json,resume_legacy,configuration_revision,state,expires_at,created_at) VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                s.id(),s.userId(),key,beginHash,s.serviceId(),s.options(),s.resume(),s.revision(),s.state(),Timestamp.from(s.expiresAt()),Timestamp.from(Instant.now()));
    }
    public String idForKey(long userId,String key) {
        var ids=jdbc.queryForList("SELECT submission_id FROM provider_registration_submission WHERE user_id=? AND idempotency_key=?",String.class,userId,key);
        if(ids.isEmpty()) throw error(HttpStatus.NOT_FOUND,"SUBMISSION_NOT_FOUND","Submission was not found");
        return ids.get(0);
    }
    public boolean hasClientFile(String id,String clientId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM provider_registration_upload WHERE submission_id=? AND client_file_id=?",Integer.class,id,clientId)>0;
    }
    public int openSessions(long userId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM provider_registration_submission WHERE user_id=? AND state='OPEN' AND expires_at>?",Integer.class,userId,Timestamp.from(Instant.now()));
    }
    public boolean optionSubmitted(long userId,long optionId) {
        var receipts=jdbc.queryForList("SELECT receipt_json FROM provider_registration_submission WHERE user_id=? AND state='SUBMITTED'",String.class,userId);
        // Inspect only the dedicated optionIds array, not incidental IDs elsewhere in completion.
        var mapper=new com.fasterxml.jackson.databind.ObjectMapper();
        for(String receipt:receipts) try {
            for(var id:mapper.readTree(receipt).path("optionIds")) if(id.asLong()==optionId) return true;
        } catch(java.io.IOException e) { throw new IllegalStateException("Invalid stored receipt",e); }
        return false;
    }
    public boolean isReferenced(String key) {
        String like="%"+key+"%";
        return jdbc.queryForObject("SELECT (SELECT COUNT(*) FROM service_provider_document WHERE document_url=? OR parts_json LIKE ?) + (SELECT COUNT(*) FROM provider_professional_certificate WHERE document_key=?) + (SELECT COUNT(*) FROM provider_education_qualification WHERE document_key=?) + (SELECT COUNT(*) FROM provider_custom_field_submission WHERE value_json LIKE ?) + (SELECT COUNT(*) FROM provider_evidence_revision WHERE payload_json LIKE ? OR before_json LIKE ?)",Long.class,key,like,key,key,like,like,like)>0;
    }
    public List<File> files(String session) {
        return jdbc.query("SELECT * FROM provider_registration_upload WHERE submission_id=? ORDER BY upload_id", (r,n) -> new File(
                r.getString("upload_id"),r.getString("object_key"),r.getString("content_type"),r.getLong("byte_size"),r.getString("content_hash"),r.getString("state")),session);
    }
    public File reserve(String session, String clientId, File file) {
        var rows = jdbc.queryForList("SELECT upload_id FROM provider_registration_upload WHERE submission_id=? AND client_file_id=?",session,clientId);
        if (!rows.isEmpty()) {
            var existing = files(session).stream().filter(f -> f.id().equals(rows.get(0).get("upload_id"))).findFirst().orElseThrow();
            if (!existing.hash().equals(file.hash()) || !existing.type().equals(file.type()) || existing.size()!=file.size())
                throw error(HttpStatus.CONFLICT,"UPLOAD_RETRY_CONFLICT","clientFileId already identifies different bytes");
            return existing;
        }
        jdbc.update("INSERT INTO provider_registration_upload (upload_id,submission_id,client_file_id,object_key,content_type,byte_size,content_hash,state) VALUES (?,?,?,?,?,?,?,?)",
                file.id(),session,clientId,file.key(),file.type(),file.size(),file.hash(),file.state());
        return file;
    }
    public void fileState(String id, String state) { jdbc.update("UPDATE provider_registration_upload SET state=? WHERE upload_id=?",state,id); }
    public void commit(String id, String hash, String receipt) {
        jdbc.update("UPDATE provider_registration_submission SET state='SUBMITTED',payload_hash=?,receipt_json=? WHERE submission_id=?",hash,receipt,id);
    }
    public void expire(String id) { jdbc.update("UPDATE provider_registration_submission SET state='EXPIRED' WHERE submission_id=? AND state='OPEN'",id); }
    public List<Map<String,Object>> expired(int limit) {
        return jdbc.queryForList("SELECT s.submission_id,s.user_id FROM provider_registration_submission s WHERE s.expires_at<? AND (s.state='OPEN' OR EXISTS (SELECT 1 FROM provider_registration_upload u WHERE u.submission_id=s.submission_id AND u.state IN ('RESERVED','READY'))) ORDER BY s.expires_at LIMIT ?",Timestamp.from(Instant.now()),limit);
    }
    public static ApiException error(HttpStatus status, String code, String message) { return new ApiException(status,code,message); }
}
