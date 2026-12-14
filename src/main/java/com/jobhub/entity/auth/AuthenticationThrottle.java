package com.jobhub.entity.auth;

import jakarta.persistence.*;
import lombok.*;
import java.time.LocalDateTime;

@Entity @Table(name="authentication_throttle") @Getter @Setter @NoArgsConstructor
public class AuthenticationThrottle {
    @Id @Column(length=64) private String throttleKey;
    private int attempts;
    private LocalDateTime windowStartedAt;
}
