package com.mercacount.services;

import com.mercacount.configuration.JwtService;
import com.mercacount.models.RefreshToken;
import com.mercacount.models.User;
import com.mercacount.repositories.RefreshTokenRepository;
import jakarta.transaction.Transactional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.UUID;

@Service
public class RefreshTokenService {

    @Autowired
    private RefreshTokenRepository refreshTokenRepository;

    @Autowired
    private JwtService jwtService;

    @Transactional
    public String createRefreshToken(User user) {
        return issue(user, false);
    }

    @Transactional
    public String createMcpRefreshToken(User user) {
        return issue(user, true);
    }

    // El identificador se genera en el servidor y se valida contra el JWT firmado y la BD.
    public long lifetimeMs(RefreshToken session) {
        return session.getTokenId().startsWith("mcp-") ? McpGrants.SESSION_TTL.toMillis() : jwtService.getRefreshExpirationMs();
    }

    private String issue(User user, boolean mcp) {
        RefreshToken refreshToken = new RefreshToken();
        refreshToken.setTokenId((mcp ? "mcp-" : "") + UUID.randomUUID());
        long ttlMs = lifetimeMs(refreshToken);
        refreshToken.setUser(user);
        refreshToken.setExpiresAt(LocalDateTime.now().plus(Duration.ofMillis(ttlMs)));
        refreshToken.setRevoked(false);

        refreshTokenRepository.save(refreshToken);
        return jwtService.generateRefreshToken(user.getEmail(), refreshToken.getTokenId(), ttlMs);
    }

    @Transactional
    public void revokeRefreshToken(String refreshTokenValue) {
        String tokenId = jwtService.extractTokenId(refreshTokenValue);
        RefreshToken refreshToken = refreshTokenRepository.findByTokenId(tokenId)
                .orElseThrow(() -> new IllegalArgumentException("Refresh token not found"));
        refreshToken.setRevoked(true);
        refreshTokenRepository.save(refreshToken);
    }

    @Transactional
    public String rotateRefreshToken(String refreshTokenValue, User user) {
        RefreshToken currentToken = getValidRefreshToken(refreshTokenValue, user);
        currentToken.setRevoked(true);
        refreshTokenRepository.save(currentToken);

        return issue(user, currentToken.getTokenId().startsWith("mcp-"));
    }

    @Transactional
    public RefreshToken getValidRefreshToken(String refreshTokenValue, User user) {
        String tokenId = jwtService.extractTokenId(refreshTokenValue);
        RefreshToken refreshToken = refreshTokenRepository.findByTokenId(tokenId)
                .orElseThrow(() -> new IllegalArgumentException("Refresh token not found"));

        if (refreshToken.isRevoked()) {
            throw new IllegalArgumentException("Refresh token revoked");
        }

        if (refreshToken.getExpiresAt().isBefore(LocalDateTime.now())) {
            throw new IllegalArgumentException("Refresh token expired");
        }

        if (!refreshToken.getUser().getEmail().equals(user.getEmail())) {
            throw new IllegalArgumentException("Refresh token does not belong to the user");
        }

        return refreshToken;
    }

    @Transactional
    public void deleteTokensForUser(User user) {
        refreshTokenRepository.deleteByUser(user);
    }
}
