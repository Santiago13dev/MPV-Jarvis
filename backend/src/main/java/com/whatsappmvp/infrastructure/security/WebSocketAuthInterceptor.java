package com.whatsappmvp.infrastructure.security;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.stereotype.Component;

/**
 * Exige un JWT válido en el canal en tiempo real (STOMP sobre /ws).
 *
 * El handshake HTTP de /ws es público (el navegador no puede mandar el header Authorization en un
 * WebSocket), así que la autenticación se hace en el frame CONNECT de STOMP, donde el dashboard ya
 * envía "Authorization: Bearer <token>". Sin esto cualquiera podía suscribirse a /topic/messages
 * (mensajes de clientes con nombre y teléfono) y a /topic/session (código QR de WhatsApp).
 *
 * - CONNECT sin token válido → se rechaza.
 * - SUBSCRIBE / SEND de una sesión no autenticada → se rechaza.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class WebSocketAuthInterceptor implements ChannelInterceptor {

    private final JwtTokenProvider jwtTokenProvider;
    private final UserDetailsService userDetailsService;

    @Override
    public Message<?> preSend(Message<?> message, MessageChannel channel) {
        StompHeaderAccessor accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
        if (accessor == null || accessor.getCommand() == null) {
            return message;
        }

        StompCommand command = accessor.getCommand();
        if (StompCommand.CONNECT.equals(command)) {
            accessor.setUser(authenticate(accessor.getFirstNativeHeader("Authorization")));
        } else if (StompCommand.SUBSCRIBE.equals(command) || StompCommand.SEND.equals(command)) {
            if (accessor.getUser() == null) {
                log.warn("[WS] {} rechazado: sesión sin autenticar (destino {})", command, accessor.getDestination());
                throw new AccessDeniedException("No autenticado");
            }
        }
        return message;
    }

    private UsernamePasswordAuthenticationToken authenticate(String header) {
        if (header == null || !header.startsWith("Bearer ")) {
            log.warn("[WS] CONNECT rechazado: falta el token");
            throw new AccessDeniedException("Falta el token");
        }
        String token = header.substring(7);
        try {
            String email = jwtTokenProvider.extractUsername(token);
            UserDetails user = userDetailsService.loadUserByUsername(email);
            if (!jwtTokenProvider.isTokenValid(token, user)) {
                throw new AccessDeniedException("Token inválido");
            }
            return new UsernamePasswordAuthenticationToken(user, null, user.getAuthorities());
        } catch (AccessDeniedException e) {
            throw e;
        } catch (Exception e) {
            log.warn("[WS] CONNECT rechazado: token inválido ({})", e.getMessage());
            throw new AccessDeniedException("Token inválido");
        }
    }
}
