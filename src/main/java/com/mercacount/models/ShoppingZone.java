package com.mercacount.models;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;

@Embeddable
public record ShoppingZone(@Column(length = 5) String postalCode,
                           @Column(length = 6) String lidlStoreCode,
                           @Column(length = 21) String mercadonaStoreCode,
                           @Column(length = 21) String diaStoreCode,
                           @Column(length = 21) String carrefourStoreCode) {
    public ShoppingZone(String postalCode, String lidlStoreCode, String mercadonaStoreCode) {
        this(postalCode, lidlStoreCode, mercadonaStoreCode, null, null);
    }

    public static ShoppingZone profile(User user) {
        return new ShoppingZone(user.getPostalCode(), user.getLidlStoreCode(), user.getMercadonaStoreCode(),
                user.getDiaStoreCode(), user.getCarrefourStoreCode());
    }

    public static ShoppingZone resolve(User user, ShoppingList list) {
        return list != null && list.getZone() != null ? list.getZone() : profile(user);
    }
}
