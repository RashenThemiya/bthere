package com.jobhub.service.engagement;
import com.jobhub.entity.auth.UserSession;
import com.jobhub.repository.auth.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import java.util.*;

/** A late logout from a previous account must not deactivate a device now owned by a different account. */
@Component @RequiredArgsConstructor
public class DeviceSessionLifecycle {
    private final UserDeviceRepository devices;
    public void revoke(UserSession session) {
        if(session.getDeviceId()!=null)devices.findById(session.getDeviceId())
                .filter(d -> Objects.equals(d.getUserId(),session.getUserId())).ifPresent(d -> d.setStatus("INACTIVE"));
    }
    public void all(Long user) {devices.findAllByUserIdAndStatusOrderByDeviceIdDesc(user,"ACTIVE").forEach(d -> d.setStatus("INACTIVE"));}
}
