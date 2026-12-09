package com.mercacount.services;

import com.mercacount.models.EmailVerificationToken;
import com.mercacount.models.User;
import com.mercacount.repositories.EmailVerificationTokenRepository;
import com.mercacount.repositories.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.Base64;

@Service
public class EmailVerificationService {

    private static final Logger log = LoggerFactory.getLogger(EmailVerificationService.class);

    @Autowired
    private EmailVerificationTokenRepository tokenRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private EmailService emailService;

    @Value("${application.frontend-base-url:http://localhost:4200}")
    private String frontendBaseUrl;

    @Value("${application.test-mode:false}")
    private boolean testMode;

    private static final SecureRandom RANDOM = new SecureRandom();

    public String createVerificationToken(User user) {
        String tokenValue = generateRandomToken();

        EmailVerificationToken token = new EmailVerificationToken();
        token.setToken(tokenValue);
        token.setUser(user);
        token.setExpiresAt(LocalDateTime.now().plusHours(24));
        token.setUsed(false);

        tokenRepository.save(token);

        if (testMode) {
            log.info("[TEST MODE] Verification token for {}: {}", user.getEmail(), tokenValue);
            log.info("[TEST MODE] Confirm URL: {}/confirm-email?token={}", frontendBaseUrl.trim(), tokenValue);
        }

        emailService.sendEmailConfirmation(user, tokenValue, frontendBaseUrl.trim());

        return tokenValue;
    }

    @Transactional
    public void confirmEmail(String tokenValue) {
        EmailVerificationToken token = tokenRepository.findByToken(tokenValue)
                .orElseThrow(() -> new IllegalArgumentException("Invalid verification token"));

        if (token.isUsed() || token.getExpiresAt().isBefore(LocalDateTime.now())) {
            throw new IllegalArgumentException("Expired or already used verification token");
        }

        User user = token.getUser();
        user.setEmailVerified(true);
        userRepository.save(user);

        token.setUsed(true);
        tokenRepository.save(token);
    }

    private String generateRandomToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    @Transactional
    public void deleteTokensForUser(User user) {
        tokenRepository.deleteByUser(user);
    }
}

