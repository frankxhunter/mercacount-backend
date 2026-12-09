package com.mercacount.configuration;

import com.mercacount.models.User;
import com.mercacount.repositories.ListMemberRepository;
import com.mercacount.repositories.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpHeaders;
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
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketTransportRegistration;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Configuration
@EnableWebSocketMessageBroker
@RequiredArgsConstructor
public class WebSocketConfig implements WebSocketMessageBrokerConfigurer {

    private static final Pattern LIST_TOPIC = Pattern.compile("^/topic/lists/(\\d+)$");

    private final JwtService jwtService;
    private final UserDetailsService userDetailsService;
    private final UserRepository users;
    private final ListMemberRepository members;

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
            if (!jwtService.isAccessTokenValid(token, userDetails)) {
                throw new MessagingException("Unauthorized");
            }
            UsernamePasswordAuthenticationToken authentication =
                    new UsernamePasswordAuthenticationToken(userDetails, null, userDetails.getAuthorities());
            accessor.setUser(authentication);
            if (accessor.getSessionAttributes() != null) {
                accessor.getSessionAttributes().put("userEmail", username);
            }
        } catch (MessagingException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            throw new MessagingException("Unauthorized", ex);
        }
    }

    private void authorizeSubscription(StompHeaderAccessor accessor) {
        String destination = accessor.getDestination();
        Matcher matcher = destination == null ? null : LIST_TOPIC.matcher(destination);
        String email = accessor.getUser() != null ? accessor.getUser().getName() : null;
        if (email == null && accessor.getSessionAttributes() != null) {
            email = (String) accessor.getSessionAttributes().get("userEmail");
        }
        if (matcher == null || !matcher.matches() || email == null) {
            throw new MessagingException("Forbidden");
        }
        User user = users.findByEmail(email).orElse(null);
        Long listId = Long.valueOf(matcher.group(1));
        if (user == null || !members.existsByListIdAndUserId(listId, user.getId())) {
            throw new MessagingException("Forbidden");
        }
    }

    @Override
    public void configureWebSocketTransport(WebSocketTransportRegistration registration) {
        registration.setMessageSizeLimit(128 * 1024);
        registration.setSendBufferSizeLimit(512 * 1024);
        registration.setSendTimeLimit(20000);
    }
}
