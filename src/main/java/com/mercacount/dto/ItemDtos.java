package com.mercacount.dto;

import com.mercacount.dto.CatalogDtos.ProductResponse;
import com.mercacount.models.Item;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

import java.time.Instant;
import java.util.List;

public final class ItemDtos {
    private ItemDtos() {
    }

    public record RecurrenceRequest(
            @NotNull(message = "Recurrence is required")
            @Min(value = 1, message = "Recurrence must be at least 1")
            @Max(value = 99, message = "Recurrence must be at most 99")
            Integer every,
            @NotBlank(message = "Recurrence unit is required")
            @Pattern(regexp = "day|week|month|year", message = "Invalid recurrence unit")
            String unit) {
    }

    public record CreateItemRequest(
            @NotNull(message = "Product is required")
            Long productId,
            @NotNull(message = "Quantity is required")
            @Min(value = 1, message = "Quantity must be at least 1")
            Integer quantity,
            @NotBlank(message = "Kind is required")
            @Pattern(regexp = "once|recurring", message = "Kind must be once or recurring")
            String kind,
            @Valid RecurrenceRequest recurrence,
            @NotEmpty(message = "At least one participant is required")
            List<@NotNull Long> participantIds,
            @jakarta.validation.constraints.Size(max = 21) String nearbyCode) {
        public CreateItemRequest(Long productId, Integer quantity, String kind, RecurrenceRequest recurrence, List<Long> participantIds) {
            this(productId, quantity, kind, recurrence, participantIds, null);
        }
    }

    public record UpdateItemRequest(
            @Min(value = 1, message = "Quantity must be at least 1")
            Integer quantity,
            @Pattern(regexp = "once|recurring", message = "Kind must be once or recurring")
            String kind,
            @Valid RecurrenceRequest recurrence,
            List<@NotNull Long> participantIds) {
    }

    public record RecurrenceResponse(int every, String unit) {
    }

    public record ItemResponse(
            Long id,
            ProductResponse product,
            int quantity,
            String kind,
            RecurrenceResponse recurrence,
            Instant nextAppearance,
            String state,
            Long addedBy,
            List<Long> participantIds, String nearbyCode, String nearbyName) {

        public static ItemResponse from(Item item) {
            RecurrenceResponse recurrence = item.getRecurrenceEvery() == null || item.getRecurrenceUnit() == null
                    ? null
                    : new RecurrenceResponse(item.getRecurrenceEvery(), item.getRecurrenceUnit());
            return new ItemResponse(item.getId(), ProductResponse.from(item.getProduct()), item.getQuantity(),
                    item.getKind(), recurrence, item.getNextAppearance(), item.getState(), item.getAddedBy(),
                    List.copyOf(item.getParticipantIds()), item.getNearbyCode(), item.getNearbyName());
        }
    }
}
