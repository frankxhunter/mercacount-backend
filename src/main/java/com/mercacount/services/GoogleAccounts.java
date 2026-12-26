package com.mercacount.services;

import com.mercacount.exceptions.GoogleUnauthorizedException;
import com.mercacount.models.User;
import com.mercacount.repositories.UserRepository;
import com.mercacount.services.GoogleTokenVerifier.Identity;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.MailException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class GoogleAccounts {
    private final GoogleTokenVerifier verifier;
    private final UserRepository users;
    private final PasswordEncoder passwords;
    private final JdbcTemplate db;
    private final EmailService email;

    @Transactional
    public Optional<User> login(String token, String recoveryCode) {
        Identity identity = verifier.verify(token);
        boolean recovering = recoveryCode != null && !recoveryCode.isBlank();
        Optional<User> linked = users.findByGoogleSubject(identity.subject());
        if (linked.isPresent()) {
            if (recovering || !linked.get().isEmailVerified()) throw denied("GOOGLE_RECOVERY_INVALID");
            return linked;
        }

        var matches = users.findByEmailIgnoreCaseOrderById(identity.email());
        if (matches.isEmpty()) {
            if (recovering) throw denied("GOOGLE_RECOVERY_INVALID");
            if (!identity.authoritativeEmail()) throw denied("GOOGLE_EMAIL_CONFIRMATION_REQUIRED");
            db.update("""
                    insert into users(email, role, email_verified, google_subject)
                    values (?, 'USER', true, ?) on conflict do nothing
                    """, identity.email().toLowerCase(Locale.ROOT), identity.subject());
            return Optional.of(users.findByGoogleSubject(identity.subject())
                    .orElseThrow(() -> denied("GOOGLE_LINK_REQUIRED")));
        }

        if (matches.size() != 1) throw denied("GOOGLE_LINK_REQUIRED");
        User user = matches.getFirst();
        if (!recovering && identity.subject().equals(user.getGoogleSubject()) && user.isEmailVerified()) {
            return Optional.of(user);
        }
        if (!user.isEmailVerified() || user.getPassword() != null || user.getGoogleSubject() != null) {
            throw denied("GOOGLE_LINK_REQUIRED");
        }
        if (!recovering) {
            requestRecovery(user, identity);
            return Optional.empty();
        }
        int consumed = db.update("""
                delete from google_account_recovery
                where user_id = ? and google_subject = ? and code_hash = ? and expires_at > now()
                """, user.getId(), identity.subject(), hash(recoveryCode.trim()));
        if (consumed != 1) throw denied("GOOGLE_RECOVERY_INVALID");
        return Optional.of(bind(user, identity));
    }

    @Transactional
    public User link(long userId, String token, String password) {
        Identity identity = verifier.verify(token);
        User user = users.findForUpdateById(userId).orElseThrow(() -> denied("GOOGLE_LINK_REQUIRED"));
        if (!user.isEmailVerified() || !user.getEmail().equalsIgnoreCase(identity.email())) {
            throw denied("GOOGLE_EMAIL_MISMATCH");
        }
        if (user.getPassword() == null || !passwords.matches(password, user.getPassword())) {
            throw denied("Bad credentials");
        }
        return bind(user, identity);
    }

    private User bind(User user, Identity identity) {
        if (identity.subject().equals(user.getGoogleSubject())) return user;
        if (user.getGoogleSubject() != null) throw denied("GOOGLE_ALREADY_LINKED");
        // The unique constraint makes this atomic even when two accounts try to link concurrently.
        try {
            db.update("update users set google_subject = ? where id = ?", identity.subject(), user.getId());
        } catch (DuplicateKeyException ignored) {
            throw denied("GOOGLE_ALREADY_LINKED");
        }
        user.setGoogleSubject(identity.subject());
        return user;
    }

    private void requestRecovery(User user, Identity identity) {
        String code = UUID.randomUUID().toString();
        int inserted = db.update("""
                insert into google_account_recovery (user_id, google_subject, code_hash, expires_at)
                values (?, ?, ?, now() + interval '15 minutes')
                on conflict (user_id) do update set google_subject = excluded.google_subject,
                    code_hash = excluded.code_hash, expires_at = excluded.expires_at
                where google_account_recovery.expires_at <= now()
                """, user.getId(), identity.subject(), hash(code));
        if (inserted == 1) {
            try {
                email.sendGoogleRecovery(user, code);
            } catch (MailException ignored) {
                throw denied("GOOGLE_RECOVERY_UNAVAILABLE");
            }
        }
    }

    private static String hash(String code) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(code.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static GoogleUnauthorizedException denied(String reason) {
        return new GoogleUnauthorizedException(reason);
    }
}
