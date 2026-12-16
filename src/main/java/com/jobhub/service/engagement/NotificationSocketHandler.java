package com.jobhub.service.engagement;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.jobhub.dto.engagement.NotificationApi.SocketPong;
import com.jobhub.dto.engagement.NotificationApi.SocketUnreadCount;
import com.jobhub.security.AuthenticatedUser;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

/**
 * Live notification socket. The handshake is authenticated by the normal JWT filter and role-checked in
 * SecurityConfig; the inbox (CUSTOMER / PROVIDER) comes from the path. The server only pushes; the app may send
 * {"type":"PING"} and gets {"type":"PONG"}. Anything else from the app is ignored.
 */
@Component
@RequiredArgsConstructor
public class NotificationSocketHandler extends TextWebSocketHandler {
    private final NotificationSockets sockets;
    private final NotificationService notifications;
    private final ObjectMapper mapper;

    @Override
    public void afterConnectionEstablished(WebSocketSession session) throws Exception {
        Long userId = userId(session);
        Object audience = session.getAttributes().get(NotificationSockets.AUDIENCE);
        if (userId == null || !(audience instanceof String inbox)) {
            session.close(CloseStatus.POLICY_VIOLATION.withReason("Unauthorized"));
            return;
        }
        sockets.add(userId, inbox, session);
        sockets.send(session, new SocketUnreadCount(notifications.unreadCount(userId, inbox).unreadCount()));
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        try {
            long minute=System.currentTimeMillis()/60000;
            var attributes=session.getAttributes();
            synchronized(attributes) {
                if(!java.util.Objects.equals(attributes.get("notifications.frameMinute"),minute)) {
                    attributes.put("notifications.frameMinute",minute);attributes.put("notifications.frameCount",0);
                }
                int count=(Integer)attributes.get("notifications.frameCount")+1;attributes.put("notifications.frameCount",count);
                if(count>60) {session.close(CloseStatus.POLICY_VIOLATION.withReason("Message rate exceeded"));return;}
            }
            if(message.getPayloadLength()>1024) {session.close(CloseStatus.TOO_BIG_TO_PROCESS);return;}
            if ("PING".equals(mapper.readTree(message.getPayload()).path("type").asText())) {
                sockets.send(session, SocketPong.INSTANCE);
            }
        } catch (Exception ignored) {
            // Not JSON: ignore.
        }
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) {
        sockets.remove(session);
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        sockets.remove(session);
    }

    private static Long userId(WebSocketSession session) {
        if (session.getPrincipal() instanceof Authentication auth && auth.getPrincipal() instanceof AuthenticatedUser user) {
            return user.id();
        }
        return null;
    }
}
