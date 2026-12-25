package com.mercacount.configuration;

import com.mercacount.configuration.UserDetailsServiceImpl.AccountDetails;
import com.mercacount.repositories.ListMemberRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpHeaders;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessagingException;
import org.springframework.messaging.simp.config.ChannelRegistration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketTransportRegistration;
import org.springframework.web.socket.messaging.SessionDisconnectEvent;

import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Configuration
@EnableWebSocketMessageBroker
@RequiredArgsConstructor
public class WebSocketConfig implements WebSocketMessageBrokerConfigurer {

    private static final Pattern LIST_TOPIC = Pattern.compile("^/topic/lists/(\\d+)$");

    private final JwtService jwtService;
    private final UserDetailsService userDetailsService;
    private final ListMemberRepository members;
    private final ConcurrentHashMap<String, Long> sessions = new ConcurrentHashMap<>();

    @Override
    public void configureMessageBroker(MessageBrokerRegistry registry) {
        registry.enableSimpleBroker("/topic");
        registry.setApplicationDestinationPrefixes("/app");
    }

    @Override
    public void registerStompEndpoints(StompEndpointRegistry registry) {
        registry.addEndpoint("/ws")
                .setAllowedOriginPatterns("*"); // TODO revisar esto
    }

    @Override
    public void configureClientInboundChannel(ChannelRegistration registration) {
        registration.interceptors(new ChannelInterceptor() {
            @Override
            public Message<?> preSend(Message<?> message, MessageChannel channel) {
                StompHeaderAccessor accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
                if (accessor == null || accessor.getCommand() == null) {
                    return message;
                }
                if (StompCommand.CONNECT.equals(accessor.getCommand())) {
                    authenticate(accessor);
                } else if (StompCommand.SUBSCRIBE.equals(accessor.getCommand())) {
                    authorizeSubscription(accessor);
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
                var headers = message.getHeaders();
                String destination = SimpMessageHeaderAccessor.getDestination(headers);
                if (destination == null || !destination.startsWith("/topic/lists/")) return message;
                return canAccessList(SimpMessageHeaderAccessor.getSessionId(headers), destination) ? message : null;
            }
        });
    }

    @EventListener
    public void disconnected(SessionDisconnectEvent event) {
        sessions.remove(event.getSessionId());
    }

    private void authenticate(StompHeaderAccessor accessor) {
        String header = accessor.getFirstNativeHeader(HttpHeaders.AUTHORIZATION);
        if (header == null || !header.startsWith("Bearer ")) {
            throw new MessagingException("Unauthorized");
        }
        try {
            String token = header.substring(7);
            String username = jwtService.extractUsername(token);
            if (username == null) {
                throw new MessagingException("Unauthorized");
            }
            UserDetails userDetails = userDetailsService.loadUserByUsername(username);
            if (!(userDetails instanceof AccountDetails account) || !jwtService.isAccessTokenValid(token, account)) {
                throw new MessagingException("Unauthorized");
            }
            UsernamePasswordAuthenticationToken authentication =
                    new UsernamePasswordAuthenticationToken(userDetails, null, userDetails.getAuthorities());
            accessor.setUser(authentication);
            sessions.put(accessor.getSessionId(), account.accountId());
        } catch (MessagingException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            throw new MessagingException("Unauthorized", ex);
        }
    }

    private void authorizeSubscription(StompHeaderAccessor accessor) {
        if (!canAccessList(accessor.getSessionId(), accessor.getDestination())) {
            throw new MessagingException("Forbidden");
        }
    }

    private boolean canAccessList(String sessionId, String destination) {
        Matcher matcher = destination == null ? null : LIST_TOPIC.matcher(destination);
        Long accountId = sessionId == null ? null : sessions.get(sessionId);
        return accountId != null && matcher != null && matcher.matches()
                && members.existsByListIdAndUserId(Long.valueOf(matcher.group(1)), accountId);
    }

    @Override
    public void configureWebSocketTransport(WebSocketTransportRegistration registration) {
        registration.setMessageSizeLimit(128 * 1024);
        registration.setSendBufferSizeLimit(512 * 1024);
        registration.setSendTimeLimit(20000);
    }
}
