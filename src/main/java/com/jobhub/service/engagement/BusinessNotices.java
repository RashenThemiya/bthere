package com.jobhub.service.engagement;

import com.jobhub.entity.provider.*;
import com.jobhub.entity.finance.*;
import com.jobhub.repository.access.UserRoleRepository;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import java.util.*;

/** Recipient resolution from authoritative domain ownership, never from a mobile-supplied recipient ID. */
@Component @RequiredArgsConstructor
public class BusinessNotices {
    private final GeneralNoticeWriter writer;
    private final EntityManager em;
    private final UserRoleRepository roles;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private NoticeText texts;
    private String[] text(String type,String ref,Long id,String key,Map<String,String> context) {
        return texts==null?GeneralNoticeCatalog.text(type):texts.general(type,ref,id,key,context);
    }
    public void support(Long user,String audience,Long id,String key,String status) {
        var text=text("SUPPORT_TICKET_UPDATED","SUPPORT_TICKET",id,key,Map.of("status",status==null?"":status));
        writer.write(user,"SERVICE_PROVIDER".equals(audience)?"PROVIDER":"CUSTOMER","SUPPORT_TICKET_UPDATED",text[0],text[1],"SUPPORT_TICKET",id,key,Map.of("ticketId",id.toString(),"status",status));
    }
    public void provider(Long user,String type,String ref,Long id,String key,Map<String,String> context) {
        var text=text(type,ref,id,key,context);writer.write(user,"PROVIDER",type,text[0],text[1],ref,id,key,context);
    }
    public void account(Long user,String type,String ref,Long id,String key,Map<String,String> context) {
        if(user==null)return;
        if("SECURITY_UPDATED".equals(type)&&key!=null&&(context==null||context.isEmpty())) {
            String scope=key.startsWith("email-change:")?"EMAIL":key.startsWith("phone-change:")?"PHONE":key.startsWith("password-setup:")?"PASSWORD_SETUP":"PASSWORD";
            context=Map.of("scope",scope); // lets the push rebuild the same text; no contact details
        }
        var userRoles=roles.findActiveRoleNamesByUserId(user);var text=text(type,ref,id,key,context);
        for(String role:List.of("SERVICE_PROVIDER","CUSTOMER"))if(userRoles.contains(role))
            writer.write(user,role.equals("SERVICE_PROVIDER")?"PROVIDER":"CUSTOMER",type,text[0],text[1],ref,id,key,context);
    }
    public void providerId(Long provider,String type,String ref,Long id,String key,Map<String,String> context) {
        var p=em.find(ServiceProvider.class,provider);if(p!=null)provider(p.getUserId(),type,ref,id,key,context);
    }
    public void assignment(Long assignment,String type,String ref,Long id,String key,Map<String,String> context) {
        var a=em.find(ServiceProviderTypeAssignment.class,assignment);
        if(a!=null)providerId(a.getServiceProviderId(),type,ref,id,key,context);
    }
    public void audit(String action,String entity,Long id,Long auditId) {
        if(id==null)return;
        String key="audit:"+auditId;
        if("USER_STATUS_UPDATED".equals(action))account(id,"ACCOUNT_RESTRICTION_UPDATED","USER",id,key,Map.of());
        else if("USER_PASSWORD_RESET".equals(action))account(id,"SECURITY_UPDATED","USER",id,key,Map.of());
        else if(Set.of("PROVIDER_SUSPENDED_FOR_CANCELLATIONS","PROVIDER_REACTIVATED").contains(action))
            providerId(id,"ACCOUNT_RESTRICTION_UPDATED",entity,id,key,Map.of());
        else if(Set.of("BANK_ACCOUNT_VERIFIED","BANK_ACCOUNT_REJECTED").contains(action)) {
            var method=em.find(PaymentInstrument.class,id);
            if(method!=null)account(method.getUserId(),"BANK_ACCOUNT_REVIEW_UPDATED",entity,id,key,Map.of("status",method.getStatus()));
        } else if("WALLET_POSTED".equals(action)) {
            var users=em.createQuery("select distinct w.userId from WalletLedgerEntry e, Wallet w where e.operationId=:id and e.walletId=w.walletId",Long.class).setParameter("id",id).getResultList();
            for(Long user:users)account(user,"WALLET_UPDATED",entity,id,"wallet:"+id,Map.of("transactionId",id.toString()));
        } else if("WITHDRAWAL_REQUESTED".equals(action)) {
            var intent=em.find(GatewayIntent.class,id);
            if(intent!=null)account(intent.getUserId(),"WITHDRAWAL_REQUESTED",entity,id,"withdrawal-request:"+id,Map.of("withdrawalId",id.toString()));
        } else if(Set.of("PROVIDER_PENALTY_COLLECTED","PROVIDER_PENALTY_WAIVED").contains(action)) {
            var penalty=em.find(com.jobhub.entity.job.ProviderPenalty.class,id);
            if(penalty!=null)provider(penalty.getProviderUserId(),"PENALTY_UPDATED",entity,id,key,Map.of("status",penalty.getStatus()));
        } else if("PROVIDER_CANCELLED_PAID_BOOKING".equals(action)) {
            var penalties=em.createQuery("select p from ProviderPenalty p where p.jobId=:id",com.jobhub.entity.job.ProviderPenalty.class).setParameter("id",id).getResultList();
            for(var penalty:penalties)provider(penalty.getProviderUserId(),"PENALTY_UPDATED","PROVIDER_PENALTY",penalty.getPenaltyId(),"penalty-created:"+penalty.getPenaltyId(),Map.of("status",penalty.getStatus()));
        }
    }
}
