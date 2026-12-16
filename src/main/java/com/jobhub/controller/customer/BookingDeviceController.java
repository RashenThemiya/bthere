package com.jobhub.controller.customer;
import com.jobhub.entity.auth.UserDevice;
import com.jobhub.repository.auth.*;
import com.jobhub.security.AuthenticatedUser;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;
import java.time.LocalDateTime;

@RestController @RequiredArgsConstructor @RequestMapping("/api/v1/me/booking-devices")
public class BookingDeviceController {
    private final UserDeviceRepository devices;
    private final UserRepository users;
    private final com.jobhub.service.engagement.DeviceRegistrationService registration;
    public record Registration(@NotBlank @Size(max=4096) String token,
                               @NotBlank @Pattern(regexp="ANDROID|IOS") String platform,
                               @Size(max=100) String deviceName,
                               @Pattern(regexp="[A-Za-z0-9_-]{8,100}") String installationId,
                               @Pattern(regexp="CUSTOMER|PROVIDER") String app,
                               @Pattern(regexp="GRANTED|DENIED|PROVISIONAL|UNKNOWN") String notificationPermission) {
        public Registration(String token,String platform,String name) {this(token,platform,name,null,null,null);}
        @Override public String toString(){return "DeviceRegistration[REDACTED]";}
    }
    public record Registered(Long deviceId) {}
    @PostMapping
    public Registered register(@AuthenticationPrincipal AuthenticatedUser user,@Valid @RequestBody Registration input) {
        return new Registered(registration.register(user,input));
    }
    @PostMapping("/{id}/heartbeat") @Transactional
    public Registered heartbeat(@AuthenticationPrincipal AuthenticatedUser user,@PathVariable Long id) {
        var d=devices.findById(id).filter(v -> user.id().equals(v.getUserId())&&"ACTIVE".equals(v.getStatus()))
                .orElseThrow(() -> new com.jobhub.exception.ResourceNotFoundException("Device not found"));
        d.setLastActiveAt(LocalDateTime.now(java.time.ZoneOffset.UTC));return new Registered(id);
    }
    @DeleteMapping("/{id}") @Transactional
    public void unregister(@AuthenticationPrincipal AuthenticatedUser user,@PathVariable Long id) {
        var d=devices.findById(id).filter(v -> user.id().equals(v.getUserId()))
                .orElseThrow(() -> new com.jobhub.exception.ResourceNotFoundException("Device not found"));
        d.setStatus("INACTIVE");
    }
}
