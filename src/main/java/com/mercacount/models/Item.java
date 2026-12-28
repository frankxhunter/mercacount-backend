package com.mercacount.models;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

@Getter
@Setter
@NoArgsConstructor
@Entity
@Table(name = "items")
public class Item {

    public static final String KIND_ONCE = "once";
    public static final String KIND_RECURRING = "recurring";
    public static final String STATE_ACTIVE = "active";
    public static final String STATE_SCHEDULED = "scheduled";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "list_id", nullable = false)
    private Long listId;

    @ManyToOne(fetch = FetchType.EAGER, optional = false)
    @JoinColumn(name = "product_id", nullable = false)
    private Product product;

    private String nearbyCode;
    private String nearbyName;

    @Column(nullable = false)
    private int quantity;

    @Column(nullable = false, length = 10)
    private String kind;

    @Column(name = "recurrence_every")
    private Integer recurrenceEvery;

    @Column(name = "recurrence_unit", length = 10)
    private String recurrenceUnit;

    @Column(name = "next_appearance")
    private Instant nextAppearance;

    @Column(nullable = false, length = 10)
    private String state;

    @Column(name = "added_by", nullable = false)
    private Long addedBy;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @ElementCollection(fetch = FetchType.EAGER)
    @CollectionTable(name = "item_participants", joinColumns = @JoinColumn(name = "item_id"))
    @Column(name = "user_id", nullable = false)
    private List<Long> participantIds = new ArrayList<>();
}
