package com.mercacount.models;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;

@Embeddable
public record ShoppingZone(@Column(length = 5) String postalCode,
                           @Column(length = 6) String lidlStoreCode,
                           @Column(length = 21) String mercadonaStoreCode) {
    public static ShoppingZone profile(User user) {
        return new ShoppingZone(user.getPostalCode(), user.getLidlStoreCode(), user.getMercadonaStoreCode());
    }

    public static ShoppingZone resolve(User user, ShoppingList list) {
        return list != null && list.getZone() != null ? list.getZone() : profile(user);
    }
}
