package com.mercacount.models;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.HashMap;

@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "order_lines")
public class OrderLine {

    @ElementCollection
    @org.hibernate.annotations.BatchSize(size = 64)
    @CollectionTable(name = "order_line_shares", joinColumns = @JoinColumn(name = "order_line_id"))
    @MapKeyColumn(name = "user_id")
    @Column(name = "cents", nullable = false)
    private Map<Long, Integer> shares = new HashMap<>();

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "order_id", nullable = false)
    private ShoppingOrder order;

    @Column(name = "product_id")
    private Long productId;

    @Column(nullable = false)
    private String name;

    @Column(nullable = false, length = 30)
    private String store = "mercadona";

    @Column(nullable = false)
    private int quantity;

    @Column(name = "unit_price_cents", nullable = false)
    private int unitPriceCents;

    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "order_line_participants", joinColumns = @JoinColumn(name = "order_line_id"))
    @Column(name = "user_id", nullable = false)
    private List<Long> participantIds = new ArrayList<>();
}
