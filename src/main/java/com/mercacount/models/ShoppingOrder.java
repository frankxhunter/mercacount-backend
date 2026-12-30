package com.mercacount.models;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.HashMap;

@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "orders")
public class ShoppingOrder {

    @ElementCollection
    @org.hibernate.annotations.BatchSize(size = 64)
    @CollectionTable(name = "order_shipping_shares", joinColumns = @JoinColumn(name = "order_id"))
    @MapKeyColumn(name = "user_id")
    @Column(name = "cents", nullable = false)
    private Map<Long, Integer> shippingShares = new HashMap<>();

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "list_id", nullable = false)
    private Long listId;

    @Column(name = "paid_by", nullable = false)
    private Long paidBy;

    @Column(name = "shipping_cents", nullable = false)
    private int shippingCents;

    @Column(name = "shipping_participant_ids")
    private Long[] shippingParticipantIds;

    @Column(name = "total_cents", nullable = false)
    private int totalCents;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "purchase_date", nullable = false)
    private LocalDate purchaseDate;

    @OneToMany(mappedBy = "order", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.LAZY)
    @OrderBy("id")
    private List<OrderLine> lines = new ArrayList<>();

    public void addLine(OrderLine line) {
        line.setOrder(this);
        lines.add(line);
    }
}
