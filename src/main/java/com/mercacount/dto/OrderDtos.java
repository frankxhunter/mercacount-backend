package com.mercacount.dto;

import com.mercacount.models.OrderLine;
import com.mercacount.models.ShoppingOrder;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

public final class OrderDtos {
    private OrderDtos() {
    }

    public record NewOrderLineRequest(
            @NotNull(message = "Item is required")
            Long itemId,
            @NotNull(message = "Quantity is required")
            @Min(value = 1, message = "Quantity must be at least 1")
            Integer quantity,
            @Min(1) Integer unitPriceCents,
            Map<Long, Integer> shares) {
        public NewOrderLineRequest(Long itemId, Integer quantity, Integer price) {
            this(itemId, quantity, price, null);
        }

        public NewOrderLineRequest(Long itemId, Integer quantity) {
            this(itemId, quantity, null);
        }
    }

    public record CreateOrderRequest(
            LocalDate purchaseDate,
            @NotNull(message = "Payer is required")
            Long paidBy,
            @NotNull(message = "Shipping is required")
            @Min(value = 0, message = "Shipping cannot be negative")
            Integer shippingCents,
            @NotEmpty(message = "At least one line is required")
            List<@NotNull @Valid NewOrderLineRequest> lines,
            Map<Long, Integer> shippingShares) {
        public CreateOrderRequest(LocalDate date, Long payer, Integer shipping, List<NewOrderLineRequest> lines) {
            this(date, payer, shipping, lines, null);
        }
    }

    public record OrderLineResponse(
            Long productId,
            String name, String store,
            int quantity,
            int unitPriceCents,
            List<Long> participantIds, Map<Long, Integer> shares) {

        public static OrderLineResponse from(OrderLine line) {
            return new OrderLineResponse(line.getProductId(), line.getName(), line.getStore(), line.getQuantity(),
                    line.getUnitPriceCents(), List.copyOf(line.getParticipantIds()), Map.copyOf(line.getShares()));
        }
    }

    public record OrderResponse(
            Long id,
            Instant createdAt,
            LocalDate purchaseDate,
            Long paidBy,
            int shippingCents,
            List<Long> shippingParticipantIds,
            int totalCents,
            List<OrderLineResponse> lines, Map<Long, Integer> shippingShares) {

        public static OrderResponse from(ShoppingOrder order) {
            return new OrderResponse(order.getId(), order.getCreatedAt(), order.getPurchaseDate(), order.getPaidBy(),
                    order.getShippingCents(), order.getShippingParticipantIds() == null
                            ? null : List.of(order.getShippingParticipantIds()), order.getTotalCents(),
                    order.getLines().stream().map(OrderLineResponse::from).toList(), Map.copyOf(order.getShippingShares()));
        }
    }

    public record BalanceResponse(Long userId, long balanceCents) {
    }
}
