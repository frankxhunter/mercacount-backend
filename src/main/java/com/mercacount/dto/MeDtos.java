package com.mercacount.dto;

import com.mercacount.models.User;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public final class MeDtos {
    private MeDtos() {
    }

    public record MeResponse(Long id, String email, String displayName, String postalCode, boolean emailVerified, boolean googleLinked, String lidlStoreCode, String mercadonaStoreCode,
                             String diaStoreCode, String carrefourStoreCode) {
        public static MeResponse from(User u) {
            return new MeResponse(u.getId(), u.getEmail(), u.getDisplayName(), u.getPostalCode(), u.isEmailVerified(), u.getGoogleSubject() != null, u.getLidlStoreCode(), u.getMercadonaStoreCode(),
                    u.getDiaStoreCode(), u.getCarrefourStoreCode());
        }
    }

    public record GoogleLinkRequest(@NotBlank @Size(max = 8192) String token,
                                    @NotBlank @Size(max = 255) String password) {}

    public record UpdateMeRequest(
            @Size(min = 1, max = 50, message = "Display name must have between 1 and 50 characters")
            String displayName,
            @Pattern(regexp = "^\\d{5}$", message = "Postal code must have 5 digits")
            String postalCode,
            @Pattern(regexp = "(?:ES[0-9]{4})?") String lidlStoreCode,
            @Pattern(regexp = "(?:[nwr][0-9]{1,20})?") String mercadonaStoreCode,
            @Pattern(regexp = "(?:[nwr][0-9]{1,20})?") String diaStoreCode,
            @Pattern(regexp = "(?:[nwr][0-9]{1,20})?") String carrefourStoreCode) {
    }

    public record DeviceTokenRequest(
            @NotBlank(message = "The token is required")
            @Size(max = 512, message = "Token too long")
            String token) {
    }
}
