package com.ares.config;

import com.ares.domain.entity.User;
import com.ares.repository.UserRepository;
import com.ares.security.JwtProvider;
import com.ares.service.ResourceAccessService;
import org.junit.jupiter.api.Test;
import org.springframework.messaging.MessagingException;
import org.springframework.messaging.Message;
import org.springframework.messaging.simp.config.ChannelRegistration;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.HashMap;
import java.util.Optional;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;

class WebSocketConfigTest {

    @Test
    void removesTokenWhenTransportDisconnectsWithoutStompDisconnectFrame() {
        WebSocketConfig config = new WebSocketConfig(
                mock(JwtProvider.class), mock(UserRepository.class), mock(ResourceAccessService.class));
        ConcurrentHashMap<String, String> tokens =
                (ConcurrentHashMap<String, String>) ReflectionTestUtils.getField(config, "sessionTokens");
        tokens.put("abrupt-session", "secret-token");
        org.springframework.web.socket.messaging.SessionDisconnectEvent event =
                mock(org.springframework.web.socket.messaging.SessionDisconnectEvent.class);
        when(event.getSessionId()).thenReturn("abrupt-session");

        config.cleanupDisconnectedSession(event);

        assertNull(tokens.get("abrupt-session"));
    }

    @Test
    void authorizesRobotStatusSubscriptionUsingCurrentUserAssignment() {
        JwtProvider jwt = mock(JwtProvider.class);
        UserRepository users = mock(UserRepository.class);
        ResourceAccessService access = mock(ResourceAccessService.class);
        WebSocketConfig config = new WebSocketConfig(jwt, users, access);
        when(jwt.validate("token")).thenReturn(true);
        when(jwt.getUsername("token")).thenReturn("operator1");
        when(users.findByUsername("operator1")).thenReturn(Optional.of(User.builder()
                .username("operator1")
                .role(User.Role.OPERATOR)
                .status(User.UserStatus.APPROVED)
                .build()));
        StompHeaderAccessor accessor = subscription("/topic/status/robot-01", "token");

        ReflectionTestUtils.invokeMethod(config, "authorizeSubscription", accessor);

        verify(access).requireRobotAccess(
                org.mockito.ArgumentMatchers.argThat(authentication ->
                        "operator1".equals(authentication.getName())),
                org.mockito.ArgumentMatchers.eq("robot-01"));
    }

    @Test
    void rejectsSubscriptionWhenStoredJwtHasExpired() {
        JwtProvider jwt = mock(JwtProvider.class);
        WebSocketConfig config = new WebSocketConfig(
                jwt, mock(UserRepository.class), mock(ResourceAccessService.class));
        when(jwt.validate("expired-token")).thenReturn(false);

        assertThrows(MessagingException.class, () -> ReflectionTestUtils.invokeMethod(
                config,
                "authorizeSubscription",
                subscription("/topic/status/robot-01", "expired-token")));
    }

    @Test
    void outboundInterceptorRevalidatesJwtApprovalAndAssignmentForEveryDelivery() {
        JwtProvider jwt = mock(JwtProvider.class);
        UserRepository users = mock(UserRepository.class);
        ResourceAccessService access = mock(ResourceAccessService.class);
        WebSocketConfig config = new WebSocketConfig(jwt, users, access);
        User approved = User.builder().username("operator1")
                .role(User.Role.OPERATOR).status(User.UserStatus.APPROVED).build();
        when(jwt.validate("token")).thenReturn(true);
        when(jwt.getUsername("token")).thenReturn("operator1");
        when(users.findByUsername("operator1")).thenReturn(Optional.of(approved));
        ChannelInterceptor outbound = outboundInterceptor(config);

        Message<?> message = outboundMessage("/topic/status/robot-01", "token");
        assertSame(message, outbound.preSend(message, mock(org.springframework.messaging.MessageChannel.class)));

        when(jwt.validate("token")).thenReturn(false);
        assertNull(outbound.preSend(message, mock(org.springframework.messaging.MessageChannel.class)));

        when(jwt.validate("token")).thenReturn(true);
        when(users.findByUsername("operator1")).thenReturn(Optional.of(User.builder()
                .username("operator1").role(User.Role.OPERATOR)
                .status(User.UserStatus.REJECTED).build()));
        assertNull(outbound.preSend(message, mock(org.springframework.messaging.MessageChannel.class)));

        when(users.findByUsername("operator1")).thenReturn(Optional.of(approved));
        doThrow(new AccessDeniedException("assignment revoked"))
                .when(access).requireRobotAccess(
                        org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.eq("robot-01"));
        assertNull(outbound.preSend(message, mock(org.springframework.messaging.MessageChannel.class)));
    }

    private StompHeaderAccessor subscription(String destination, String token) {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.SUBSCRIBE);
        accessor.setDestination(destination);
        accessor.setSessionAttributes(new HashMap<>());
        accessor.getSessionAttributes().put("ares.websocket.token", token);
        return accessor;
    }

    @SuppressWarnings("unchecked")
    private ChannelInterceptor outboundInterceptor(WebSocketConfig config) {
        ChannelRegistration registration = new ChannelRegistration();
        config.configureClientOutboundChannel(registration);
        List<ChannelInterceptor> interceptors = ReflectionTestUtils.invokeMethod(
                registration, "getInterceptors");
        return interceptors.get(0);
    }

    private Message<?> outboundMessage(String destination, String token) {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.MESSAGE);
        accessor.setDestination(destination);
        accessor.setSessionId("session-1");
        accessor.setSessionAttributes(new HashMap<>());
        accessor.getSessionAttributes().put("ares.websocket.token", token);
        return MessageBuilder.createMessage("payload", accessor.getMessageHeaders());
    }
}
