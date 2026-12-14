package com.whatsappmvp.infrastructure.security;

import org.junit.jupiter.api.Test;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** El canal en vivo (/ws) exige el JWT del dashboard: sin él no se puede leer nada. */
class WebSocketAuthInterceptorTest {

    private final JwtTokenProvider jwt = mock(JwtTokenProvider.class);
    private final UserDetailsService users = mock(UserDetailsService.class);
    private final WebSocketAuthInterceptor interceptor = new WebSocketAuthInterceptor(jwt, users);
    private final MessageChannel channel = mock(MessageChannel.class);
    private final UserDetails admin = User.withUsername("admin@bendito.com").password("x").authorities(List.of()).build();

    private Message<byte[]> frame(StompCommand command, String authorization) {
        StompHeaderAccessor accessor = StompHeaderAccessor.create(command);
        if (authorization != null) accessor.addNativeHeader("Authorization", authorization);
        if (command == StompCommand.SUBSCRIBE) accessor.setDestination("/topic/session");
        accessor.setLeaveMutable(true);
        return MessageBuilder.createMessage(new byte[0], accessor.getMessageHeaders());
    }

    @Test
    void connectSinTokenSeRechaza() {
        assertThatThrownBy(() -> interceptor.preSend(frame(StompCommand.CONNECT, null), channel))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void connectConTokenInvalidoSeRechaza() {
        when(jwt.extractUsername("malo")).thenThrow(new RuntimeException("firma inválida"));
        assertThatThrownBy(() -> interceptor.preSend(frame(StompCommand.CONNECT, "Bearer malo"), channel))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void connectConTokenValidoQuedaAutenticado() {
        when(jwt.extractUsername("bueno")).thenReturn("admin@bendito.com");
        when(users.loadUserByUsername("admin@bendito.com")).thenReturn(admin);
        when(jwt.isTokenValid("bueno", admin)).thenReturn(true);
        Message<?> result = interceptor.preSend(frame(StompCommand.CONNECT, "Bearer bueno"), channel);
        StompHeaderAccessor accessor = StompHeaderAccessor.wrap(result);
        assertThat(accessor.getUser()).isNotNull();
        assertThat(accessor.getUser().getName()).isEqualTo("admin@bendito.com");
    }

    @Test
    void suscribirseSinSesionAutenticadaSeRechaza() {
        assertThatThrownBy(() -> interceptor.preSend(frame(StompCommand.SUBSCRIBE, null), channel))
                .isInstanceOf(AccessDeniedException.class);
    }
}
