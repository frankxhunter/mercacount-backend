package com.mercacount.services;

import com.google.api.client.googleapis.auth.oauth2.GoogleIdToken;
import com.google.api.client.googleapis.auth.oauth2.GoogleIdToken.Payload;
import com.google.api.client.googleapis.auth.oauth2.GoogleIdTokenVerifier;
import com.google.api.client.googleapis.javanet.GoogleNetHttpTransport;
import com.google.api.client.json.gson.GsonFactory;
import com.mercacount.exceptions.GoogleUnauthorizedException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.security.GeneralSecurityException;
import java.util.Collections;
import java.util.Locale;

@Service
public class GoogleTokenVerifier {

    private final GoogleIdTokenVerifier verifier;

    public GoogleTokenVerifier(@Value("${GOOGLE_CLIENT_ID}") String googleClientId) throws Exception {
        verifier = new GoogleIdTokenVerifier.Builder(
                GoogleNetHttpTransport.newTrustedTransport(),
                new GsonFactory()
        ).setAudience(Collections.singletonList(googleClientId)).build();
    }

    public Identity verify(String token) {
        try {
            GoogleIdToken idToken = verifier.verify(token);
            if (idToken != null) {
                Payload payload = idToken.getPayload();
                if (payload != null && Boolean.TRUE.equals(payload.getEmailVerified())) {
                    String subject = payload.getSubject();
                    String email = payload.getEmail();
                    if (subject != null && !subject.isBlank() && subject.length() <= 255
                            && email != null && email.contains("@") && email.length() <= 255) {
                        boolean authoritative = email.toLowerCase(Locale.ROOT).endsWith("@gmail.com")
                                || (payload.getHostedDomain() != null && !payload.getHostedDomain().isBlank());
                        return new Identity(subject, email, authoritative);
                    }
                }
            }
        } catch (IllegalArgumentException | IOException | GeneralSecurityException e) {
            // Do not expose the credential or Google request details in an error response.
        }
        throw new GoogleUnauthorizedException("Invalid Google token");
    }

    public record Identity(String subject, String email, boolean authoritativeEmail) {}
}
