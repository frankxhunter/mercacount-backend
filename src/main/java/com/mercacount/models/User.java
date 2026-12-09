package com.mercacount.models;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.*;
import lombok.Data;

import java.util.List;

@Data
@Entity
@Table(name = "users")
public class User {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private long id;
    @Column(unique = true)
    private String email;
    @JsonIgnore
    private String password;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private Roles role;
    private boolean emailVerified = false;
    @Column(length = 50)
    private String displayName;
    @Column(length = 5)
    private String postalCode;
    @JsonIgnore
    @Column(length = 512)
    private String deviceToken;
}
