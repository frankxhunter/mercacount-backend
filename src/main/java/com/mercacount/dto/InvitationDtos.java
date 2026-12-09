package com.mercacount.dto;

import com.mercacount.models.Invitation;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

import java.time.Instant;

public final class InvitationDtos {
    private InvitationDtos() {
    }

    public record CreateInvitationRequest(
            @Min(value = 1, message = "validDays must be at least 1")
            @Max(value = 30, message = "validDays must be at most 30")
            Integer validDays) {
    }

    public record InvitationResponse(Long id, String code, String link, Instant expiresAt, boolean revoked) {
        public static InvitationResponse from(Invitation inv, String frontendBaseUrl) {
            String base = frontendBaseUrl.endsWith("/")
                    ? frontendBaseUrl.substring(0, frontendBaseUrl.length() - 1) : frontendBaseUrl;
            return new InvitationResponse(inv.getId(), inv.getCode(), base + "/join/" + inv.getCode(),
                    inv.getExpiresAt(), inv.isRevoked());
        }
    }
}
