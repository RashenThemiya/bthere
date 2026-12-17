package com.jobhub.entity.chat;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.io.Serializable;
import java.time.Instant;

/** A user's last presence report from one app (CUSTOMER or PROVIDER). state is FOREGROUND or OFFLINE. */
@Entity
@Table(name = "chat_presence")
@IdClass(ChatPresence.Key.class)
@Getter
@Setter
@NoArgsConstructor
public class ChatPresence {
    @Id
    private Long userId;
    @Id
    @Column(length = 20)
    private String app;
    @Column(nullable = false, length = 10)
    private String state;
    @Column(nullable = false)
    private Instant lastSeenAt;

    @lombok.Data
    @NoArgsConstructor
    @lombok.AllArgsConstructor
    public static class Key implements Serializable {
        private Long userId;
        private String app;
    }
}
