package com.jobhub.controller.provider;

import com.jobhub.dto.engagement.NotificationApi.*;
import com.jobhub.security.AuthenticatedUser;
import com.jobhub.service.engagement.NotificationService;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import static com.jobhub.service.engagement.NotificationService.PROVIDER;

@RestController @RequiredArgsConstructor @RequestMapping("/api/v1/providers/me/notifications")
@PreAuthorize("hasRole('SERVICE_PROVIDER')")
public class ProviderNotificationController {
    private final NotificationService service;

    @GetMapping
    public Page<NotificationView> list(@AuthenticationPrincipal AuthenticatedUser user,
                                       @RequestParam(defaultValue = "false") boolean unreadOnly,
                                       @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size,
                                       @RequestParam(required=false) String category,@RequestParam(required=false) String type) {
        return service.list(user.id(), PROVIDER, unreadOnly, page, size,category,type);
    }

    @GetMapping("/unread-count")
    public UnreadCount unreadCount(@AuthenticationPrincipal AuthenticatedUser user) {
        return service.unreadCount(user.id(), PROVIDER);
    }
    @GetMapping("/{notificationId}")
    public NotificationView detail(@AuthenticationPrincipal AuthenticatedUser user,@PathVariable Long notificationId) {
        return service.detail(user.id(),PROVIDER,notificationId);
    }

    @PostMapping("/{notificationId}/read")
    public NotificationView read(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable Long notificationId) {
        return service.markRead(user.id(), PROVIDER, notificationId);
    }

    @PostMapping("/read-all")
    public ReadAll readAll(@AuthenticationPrincipal AuthenticatedUser user) {
        return service.markAllRead(user.id(), PROVIDER);
    }

    @DeleteMapping("/{notificationId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable Long notificationId) {
        service.delete(user.id(), PROVIDER, notificationId);
    }
}
