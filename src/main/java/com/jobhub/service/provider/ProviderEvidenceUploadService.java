package com.jobhub.service.provider;

import com.jobhub.dto.upload.FileUploadResponse;
import com.jobhub.service.upload.S3PrivateDocumentService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.scheduling.annotation.Scheduled;
import java.time.*;
import java.util.*;
import java.sql.Timestamp;
import java.security.MessageDigest;
import static com.jobhub.service.provider.RegistrationSubmissionStore.error;

/** Durable reservation precedes object writes; only tracked, unreferenced objects may be collected. */
@Service @RequiredArgsConstructor
public class ProviderEvidenceUploadService {
    private final JdbcTemplate jdbc;
    private final PlatformTransactionManager transactions;
    private final S3PrivateDocumentService storage;
    private final RegistrationSubmissionStore references;
    private static final Map<String,String> TYPES=Map.of("application/pdf","pdf","image/jpeg","jpg","image/png","png","image/webp","webp");
    private record Reserved(String id,String key,String type,long size,String hash,String state,Instant expires) {}
    public FileUploadResponse upload(Long user,String clientId,MultipartFile file) {
        if(clientId==null || !clientId.matches("[A-Za-z0-9_-]{8,100}")) throw error(HttpStatus.BAD_REQUEST,"INVALID_UPLOAD_KEY","Invalid clientFileId");
        String type=file.getContentType()==null?"":file.getContentType().toLowerCase(Locale.ROOT);
        if(!TYPES.containsKey(type) || file.isEmpty() || file.getSize()>10485760) throw error(HttpStatus.BAD_REQUEST,"INVALID_EVIDENCE_FILE","Use PDF, JPEG, PNG or WebP up to 10 MB");
        byte[] bytes; try { bytes=file.getBytes(); } catch(Exception e) { throw error(HttpStatus.BAD_REQUEST,"FILE_UNREADABLE","Cannot read file"); }
        RegistrationSubmissionService.validateMagic(type,bytes);
        String hash; try { hash=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); } catch(Exception e) { throw new IllegalStateException(e); }
        var tx=new TransactionTemplate(transactions);
        var reserved=tx.execute(status -> {
            lockOwner(user);
            var old=find(user,clientId);
            if(old!=null) {
                if(!old.hash().equals(hash) || !old.type().equals(type) || old.size()!=file.getSize()) throw error(HttpStatus.CONFLICT,"UPLOAD_RETRY_CONFLICT","clientFileId already identifies other bytes");
                if("DELETED".equals(old.state()) || !old.expires().isAfter(Instant.now()) && !"COMMITTED".equals(old.state())) throw error(HttpStatus.GONE,"UPLOAD_EXPIRED","Use a new clientFileId");
                return old;
            }
            if(jdbc.queryForObject("SELECT COUNT(*) FROM provider_evidence_upload WHERE user_id=? AND state IN ('RESERVED','READY')",Long.class,user)>=100)
                throw error(HttpStatus.TOO_MANY_REQUESTS,"EVIDENCE_UPLOAD_LIMIT","Too many outstanding uploads");
            String id=UUID.randomUUID().toString(),key="providers/"+user+"/documents/revisions/"+id+"/"+id+"."+TYPES.get(type); var expires=Instant.now().plus(Duration.ofHours(24));
            jdbc.update("INSERT INTO provider_evidence_upload (upload_id,user_id,client_file_id,object_key,content_type,byte_size,content_hash,state,expires_at,created_at) VALUES (?,?,?,?,?,?,?,?,?,?)",
                    id,user,clientId,key,type,file.getSize(),hash,"RESERVED",Timestamp.from(expires),Timestamp.from(Instant.now()));
            return new Reserved(id,key,type,file.getSize(),hash,"RESERVED",expires);
        });
        return tx.execute(status -> {
            lockOwner(user); var current=find(user,clientId);
            if(!Set.of("READY","COMMITTED").contains(current.state())) {
                if("DELETED".equals(current.state()) || !current.expires().isAfter(Instant.now())) throw error(HttpStatus.GONE,"UPLOAD_EXPIRED","Use a new clientFileId");
                try { storage.uploadRegistrationObject(reserved.key(),file); }
                catch(software.amazon.awssdk.core.exception.SdkException failure) { throw error(HttpStatus.SERVICE_UNAVAILABLE,"EVIDENCE_UPLOAD_RETRYABLE","Storage is unavailable; retry the same clientFileId and bytes"); }
                jdbc.update("UPDATE provider_evidence_upload SET state='READY' WHERE upload_id=?",current.id());
            }
            return new FileUploadResponse(current.key(),null,current.type(),current.size());
        });
    }
    public void requireReady(Long user,String key) {
        if(jdbc.queryForObject("SELECT COUNT(*) FROM provider_evidence_upload WHERE user_id=? AND object_key=? AND state IN ('READY','COMMITTED') AND (expires_at>? OR state='COMMITTED')",Long.class,user,key,Timestamp.from(Instant.now()))==0)
            throw error(HttpStatus.BAD_REQUEST,"EVIDENCE_UPLOAD_REQUIRED","New revision evidence must come from the tracked evidence upload endpoint");
    }
    public void retain(Long user,Set<String> keys) { keys.forEach(key -> jdbc.update("UPDATE provider_evidence_upload SET state='COMMITTED' WHERE user_id=? AND object_key=? AND state='READY'",user,key)); }
    private void lockOwner(Long user) {
        if(jdbc.queryForList("SELECT service_provider_id FROM service_provider WHERE user_id=? AND status='ACTIVE' FOR UPDATE",Long.class,user).isEmpty())
            throw error(HttpStatus.NOT_FOUND,"EVIDENCE_NOT_FOUND","Provider was not found");
    }
    private Reserved find(Long user,String client) {
        return jdbc.query("SELECT * FROM provider_evidence_upload WHERE user_id=? AND client_file_id=?",(r,n) -> new Reserved(r.getString("upload_id"),r.getString("object_key"),r.getString("content_type"),r.getLong("byte_size"),r.getString("content_hash"),r.getString("state"),r.getTimestamp("expires_at").toInstant()),user,client).stream().findFirst().orElse(null);
    }
    @Scheduled(fixedDelayString="${evidence.cleanup-ms:3600000}")
    public void cleanup() {
        for(var row:jdbc.queryForList("SELECT upload_id,user_id,object_key FROM provider_evidence_upload WHERE state IN ('RESERVED','READY') AND expires_at<? ORDER BY expires_at LIMIT 100",Timestamp.from(Instant.now()))) {
            try { new TransactionTemplate(transactions).execute(status -> {
                Long user=((Number)row.get("user_id")).longValue();
                // Also locks deleted providers, so erasure and existing owner writes cannot race collection.
                jdbc.queryForList("SELECT service_provider_id FROM service_provider WHERE user_id=? FOR UPDATE",Long.class,user);
                var states=jdbc.queryForList("SELECT state FROM provider_evidence_upload WHERE upload_id=? FOR UPDATE",String.class,row.get("upload_id"));
                if(states.isEmpty() || !Set.of("RESERVED","READY").contains(states.get(0)) || references.isReferenced((String)row.get("object_key"))) return null;
                storage.deleteEvidenceObject((String)row.get("object_key"));
                jdbc.update("UPDATE provider_evidence_upload SET state='DELETED' WHERE upload_id=?",row.get("upload_id")); return null;
            }); } catch(RuntimeException unavailable) { org.slf4j.LoggerFactory.getLogger(getClass()).warn("Evidence cleanup will retry a tracked object: {}",unavailable.getClass().getSimpleName()); }
        }
    }
}
