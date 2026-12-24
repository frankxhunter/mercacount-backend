package com.mercacount.models;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.ArrayList;
import java.util.List;

@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "order_lines")
public class OrderLine {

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
