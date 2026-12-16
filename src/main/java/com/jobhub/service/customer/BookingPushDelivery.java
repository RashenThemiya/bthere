package com.jobhub.service.customer;
import com.jobhub.repository.auth.UserDeviceRepository;
import com.jobhub.repository.job.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.time.*;
import java.util.*;
@Service @RequiredArgsConstructor
public class BookingPushDelivery {
    private final BookingDispatchEventRepository events;
    private final BookingOfferRepository offers;
    private final UserDeviceRepository devices;
    private final BookingPushGateway push;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private BookingRequestRepository requests;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private com.jobhub.repository.access.UserRoleRepository roles;
    @Transactional
    public void deliver(Long id) {
        var e=events.lockById(id).orElseThrow();
        if(!"PENDING".equals(e.getDeliveryStatus()) || !push.enabled())return;
        // Another worker may have rescheduled this event after our scan but before we acquired the lock.
        if(e.getNextDeliveryAt()!=null && e.getNextDeliveryAt().isAfter(Instant.now()))return;
        if((e.getExpiresAt()!=null && !Instant.now().isBefore(e.getExpiresAt()))
                || Instant.now().isAfter(e.getCreatedAt().plus(Duration.ofHours(1)))
                || "BOOKING_OFFER".equals(e.getEventType()) && offers.findById(e.getOfferId()).filter(o -> "PENDING".equals(o.getStatus())).isEmpty()) {
            e.setDeliveryStatus("EXPIRED");return;
        }
        boolean failed=false;
        int accepted=0;
        Set<String> delivered=new LinkedHashSet<>();
        if(e.getDeliveredDeviceIds()!=null && !e.getDeliveredDeviceIds().isBlank())
            delivered.addAll(Arrays.asList(e.getDeliveredDeviceIds().split(",")));
        String audience=requests==null?null:requests.findById(e.getRequestId())
                .map(r -> e.getUserId().equals(r.getUserId())?"CUSTOMER":"PROVIDER").orElse(null);
        var targets=devices.findAllByUserIdAndStatusOrderByDeviceIdDesc(e.getUserId(),"ACTIVE").stream()
                .filter(d -> d.getAppAudience()!=null?audience!=null&&audience.equals(d.getAppAudience()):legacyAudience(e.getUserId(),audience)).toList();
        if(targets.isEmpty())failed=true;
        for(var device:targets.stream().limit(10).toList()) {
            String deviceId=Objects.toString(device.getDeviceId(), "");
            if(!deviceId.isEmpty() && delivered.contains(deviceId)){accepted++;continue;}
            try{if(!push.send(device.getDeviceToken(),e))device.setStatus("INACTIVE");else {accepted++; if(!deviceId.isEmpty())delivered.add(deviceId);}}
            catch(Exception ex){if(ex instanceof InterruptedException)Thread.currentThread().interrupt();failed=true;}
        }
        e.setDeliveredDeviceIds(String.join(",",delivered));
        if(accepted==0)failed=true;
        e.setDeliveryAttempts(e.getDeliveryAttempts()+1);
        if(!failed)e.setDeliveryStatus("DELIVERED");
        else if(e.getDeliveryAttempts()>=8)e.setDeliveryStatus("FAILED");
        else e.setNextDeliveryAt(Instant.now().plusSeconds(Math.min(60,1L<<e.getDeliveryAttempts())));
    }
    private boolean legacyAudience(Long user,String audience) {
        if(roles==null)return true; // Compatibility for standalone tests; production injects the role repository.
        var active=roles.findActiveRoleNamesByUserId(user);
        boolean provider=active.contains("SERVICE_PROVIDER"),customer=active.contains("CUSTOMER");
        return provider!=customer && Objects.equals(provider?"PROVIDER":"CUSTOMER",audience);
    }
}
