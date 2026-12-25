package com.jobhub.service.engagement;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobhub.repository.engagement.NotificationRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;

/** Inbox and durable push work are committed with the business transaction; network calls happen in workers. */
@Component @RequiredArgsConstructor
public class GeneralNoticeWriter {
    private final JdbcTemplate jdbc;
    private final NotificationRepository rows;
    private final ObjectMapper mapper;
    private final ApplicationEventPublisher events;
    private static final Set<String> CONTEXT=Set.of("assignmentId","optionIds","documentId","revisionId","certificateId","educationId","transactionId","ticketId","withdrawalId","status","requirementId","requirementCode","answerVersion","definitionVersion","serviceTypeIds","scope");
    @Transactional
    public void write(Long user,String audience,String type,String title,String message,String referenceType,Long referenceId,String operationKey,Map<String,String> context) {
        if(user==null)return;
        if(!Set.of("PROVIDER","CUSTOMER").contains(audience))throw new IllegalArgumentException("Invalid notification audience");
        if(title==null||title.length()>255||message==null||message.length()>2000||type==null||type.length()>100)throw new IllegalArgumentException("Invalid notification text");
        var safe=new TreeMap<String,String>();
        context.forEach((key,value)-> { if(!CONTEXT.contains(key)||value==null||value.length()>2048)throw new IllegalArgumentException("Invalid notification context");safe.put(key,value); });
        String dedupe=hash(user+":"+audience+":"+type+":"+operationKey);
        String json;
        try { json=mapper.writeValueAsString(safe); } catch(Exception ex) { throw new IllegalArgumentException("Invalid notification context"); }
        var now=LocalDateTime.now();
        if(!claim(user,audience,type,operationKey))return;
        jdbc.update("INSERT INTO notification (user_id,audience,notification_type,title,message,reference_type,reference_id,notice_key,context_json,is_read,created_at) VALUES (?,?,?,?,?,?,?,?,?,false,?)",
                user,audience,type,title,message,referenceType,referenceId,dedupe,json,now);
        var n=rows.findByNoticeKey(dedupe).orElseThrow();
        jdbc.update("INSERT INTO notification_push_delivery (notification_id,state,attempts,next_attempt_at,expires_at,delivered_device_ids) VALUES (?,'PENDING',0,?,?, '')",n.getNotificationId(),now,now.plusHours(1));
        events.publishEvent(new NotificationEvents.Created(user,audience,NotificationService.view(n)));
    }
    @Transactional
    public boolean claim(Long user,String audience,String type,String operation) {
        var status=jdbc.queryForList("SELECT status FROM `user` WHERE user_id=?",String.class,user);
        if(status.stream().anyMatch("DELETED"::equals))return false;
        return jdbc.update("INSERT IGNORE INTO notification_deduplication (notice_key,user_id,created_at) VALUES (?,?,?)",
                hash(user+":"+audience+":"+type+":"+operation),user,LocalDateTime.now())==1;
    }
    private static String hash(String s) {
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));}
        catch(Exception e){throw new IllegalStateException(e);}
    }
}
