package com.ares.config;

import com.ares.security.JwtProvider;
import com.ares.repository.UserRepository;
import com.ares.service.ResourceAccessService;
import com.ares.domain.entity.User;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessagingException;
import org.springframework.messaging.simp.config.ChannelRegistration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;
import org.springframework.context.event.EventListener;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;

import java.util.List;
import java.util.Arrays;
import java.util.concurrent.ConcurrentHashMap;

@Configuration
@EnableWebSocketMessageBroker
@RequiredArgsConstructor
@Slf4j
public class WebSocketConfig implements WebSocketMessageBrokerConfigurer {

    private static final String SESSION_TOKEN = "ares.websocket.token";

    private final JwtProvider jwtProvider;
    private final UserRepository userRepository;
    private final ResourceAccessService resourceAccessService;
    private final ConcurrentHashMap<String, String> sessionTokens = new ConcurrentHashMap<>();

    @Value("${ares.allowed-origins}")
    private String allowedOrigins;

    @Override
    public void configureMessageBroker(MessageBrokerRegistry registry) {
        // 서버 → 클라이언트 브로드캐스트 prefix
        // React에서 stompClient.subscribe('/topic/sensors/1', ...) 형태로 구독
        registry.enableSimpleBroker("/topic");

        // 클라이언트 → 서버 메시지 prefix
        // React에서 stompClient.send('/app/robot/1/command', ...) 형태로 전송
        registry.setApplicationDestinationPrefixes("/app");
    }

    @Override
    public void registerStompEndpoints(StompEndpointRegistry registry) {
        registry.addEndpoint("/ws")             // WebSocket 연결 엔드포인트
                .setAllowedOrigins(Arrays.stream(allowedOrigins.split(","))
                        .map(String::trim)
                        .filter(origin -> !origin.isEmpty())
                        .toArray(String[]::new))
                .withSockJS();                  // SockJS 폴백 지원
    }

    @Override
    public void configureClientInboundChannel(ChannelRegistration registration) {
        registration.interceptors(new ChannelInterceptor() {
            @Override
            public Message<?> preSend(Message<?> message, MessageChannel channel) {
                StompHeaderAccessor accessor = MessageHeaderAccessor.getAccessor(
                        message, StompHeaderAccessor.class);
                if (accessor == null || accessor.getCommand() == null) return message;

                if (StompCommand.CONNECT.equals(accessor.getCommand())) {
                    authenticate(accessor);
                } else if (StompCommand.SUBSCRIBE.equals(accessor.getCommand())) {
                    authorizeSubscription(accessor);
                } else if (StompCommand.SEND.equals(accessor.getCommand())) {
                    throw new MessagingException("WebSocket client messages are not supported");
                } else if (StompCommand.DISCONNECT.equals(accessor.getCommand())) {
                    if (accessor.getSessionId() != null) sessionTokens.remove(accessor.getSessionId());
                }
                return message;
            }
        });
    }

    @Override
    public void configureClientOutboundChannel(ChannelRegistration registration) {
        registration.interceptors(new ChannelInterceptor() {
            @Override
            public Message<?> preSend(Message<?> message, MessageChannel channel) {
                StompHeaderAccessor accessor = MessageHeaderAccessor.getAccessor(
                        message, StompHeaderAccessor.class);
                if (accessor == null || !StompCommand.MESSAGE.equals(accessor.getCommand())) {
                    return message;
                }
                String destination = accessor.getDestination();
                String robotId = robotIdFromProtectedDestination(destination);
                if (robotId == null) return message;
                try {
                    String token = accessor.getSessionId() == null
                            ? null : sessionTokens.get(accessor.getSessionId());
                    if (token == null && accessor.getSessionAttributes() != null) {
                        Object stored = accessor.getSessionAttributes().get(SESSION_TOKEN);
                        if (stored instanceof String value) token = value;
                    }
                    org.springframework.security.core.Authentication authentication =
                            authenticationForToken(token);
                    resourceAccessService.requireRobotAccess(authentication, robotId);
                    return message;
                } catch (RuntimeException exception) {
                    log.warn("WebSocket outbound 차단 | sessionId: {} | destination: {} | reason: {}",
                            accessor.getSessionId(), destination, exception.getMessage());
                    return null;
                }
            }
        });
    }

    private void authorizeSubscription(StompHeaderAccessor accessor) {
        revalidateSession(accessor);
        if (!(accessor.getUser() instanceof org.springframework.security.core.Authentication authentication)) {
            throw new MessagingException("WebSocket authentication required");
        }
        String destination = accessor.getDestination();
        if (destination == null) throw new MessagingException("Missing subscription destination");

        String[] parts = destination.split("/");
        if (parts.length != 4 || !"topic".equals(parts[1])
                || !("sensors".equals(parts[2]) || "alert".equals(parts[2])
                || "status".equals(parts[2]))) {
            throw new MessagingException("Unsupported subscription destination");
        }
        try {
            resourceAccessService.requireRobotAccess(authentication, parts[3]);
        } catch (org.springframework.security.access.AccessDeniedException exception) {
            throw new MessagingException(exception.getMessage(), exception);
        }
    }

    private void authenticate(StompHeaderAccessor accessor) {
        String header = accessor.getFirstNativeHeader("Authorization");
        if (header == null) header = accessor.getFirstNativeHeader("authorization");
        if (header == null || !header.startsWith("Bearer ")) {
            throw new MessagingException("Missing WebSocket bearer token");
        }

        String token = header.substring(7);
        if (!jwtProvider.validate(token)) {
            throw new MessagingException("Invalid WebSocket bearer token");
        }

        String username = jwtProvider.getUsername(token);
        if (username == null || username.isBlank()) {
            throw new MessagingException("Invalid WebSocket token claims");
        }
        User user = userRepository.findByUsername(username)
                .filter(found -> found.getStatus() == User.UserStatus.APPROVED)
                .orElseThrow(() -> new MessagingException("WebSocket user is not approved"));
        String authority = "ROLE_" + user.getRole().name();
        accessor.setUser(new UsernamePasswordAuthenticationToken(
                username,
                null,
                List.of(new SimpleGrantedAuthority(authority))
        ));
        if (accessor.getSessionAttributes() != null) {
            accessor.getSessionAttributes().put(SESSION_TOKEN, token);
        }
        if (accessor.getSessionId() != null) sessionTokens.put(accessor.getSessionId(), token);
    }

    private void revalidateSession(StompHeaderAccessor accessor) {
        Object stored = accessor.getSessionAttributes() == null
                ? null : accessor.getSessionAttributes().get(SESSION_TOKEN);
        if (!(stored instanceof String token) || !jwtProvider.validate(token)) {
            throw new MessagingException("Expired WebSocket bearer token");
        }
        String username = jwtProvider.getUsername(token);
        User user = userRepository.findByUsername(username)
                .filter(found -> found.getStatus() == User.UserStatus.APPROVED)
                .orElseThrow(() -> new MessagingException("WebSocket user is not approved"));
        accessor.setUser(new UsernamePasswordAuthenticationToken(
                username,
                null,
                List.of(new SimpleGrantedAuthority("ROLE_" + user.getRole().name()))
        ));
    }

    private org.springframework.security.core.Authentication authenticationForToken(String token) {
        if (token == null || !jwtProvider.validate(token)) {
            throw new MessagingException("Expired WebSocket bearer token");
        }
        String username = jwtProvider.getUsername(token);
        if (username == null || username.isBlank()) {
            throw new MessagingException("Invalid WebSocket token claims");
        }
        User user = userRepository.findByUsername(username)
                .filter(found -> found.getStatus() == User.UserStatus.APPROVED)
                .orElseThrow(() -> new MessagingException("WebSocket user is not approved"));
        return new UsernamePasswordAuthenticationToken(
                username, null,
                List.of(new SimpleGrantedAuthority("ROLE_" + user.getRole().name())));
    }

    private String robotIdFromProtectedDestination(String destination) {
        if (destination == null) return null;
        String[] parts = destination.split("/");
        if (parts.length != 4 || !"topic".equals(parts[1])
                || !("sensors".equals(parts[2]) || "alert".equals(parts[2])
                || "status".equals(parts[2]))) return null;
        return parts[3];
    }

    @EventListener
    public void cleanupDisconnectedSession(SessionDisconnectEvent event) {
        if (event != null && event.getSessionId() != null) {
            sessionTokens.remove(event.getSessionId());
        }
    }
}
