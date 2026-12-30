package com.mercacount.services;

import com.mercacount.models.ShoppingZone;
import com.mercacount.catalog.BranchDirectory;
import com.mercacount.catalog.LidlStores;
import com.mercacount.exceptions.BadRequestException;
import com.mercacount.configuration.UserDetailsServiceImpl.AccountDetails;
import com.mercacount.exceptions.ResourceNotFoundException;
import com.mercacount.models.User;
import com.mercacount.repositories.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.security.core.Authentication;

import java.security.Principal;

@Service
@RequiredArgsConstructor
public class CurrentUserService {

    private final BranchDirectory branches;
    private final UserRepository users;
    private final LidlStores lidlStores;
    private final WarehouseService warehouseService;

    public User get(Principal principal) {
        if (principal instanceof Authentication auth && auth.getPrincipal() instanceof AccountDetails account) {
            return users.findById(account.accountId())
                    .orElseThrow(() -> new ResourceNotFoundException("User not found"));
        }
        return users.findByEmail(principal.getName())
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));
    }

    public User updateProfile(User user, String displayName, String postalCode, String lidlStoreCode, String mercadonaStoreCode,
                              String diaStoreCode, String carrefourStoreCode) {
        if (diaStoreCode != null && !diaStoreCode.isEmpty()) branches.diaPostal(diaStoreCode);
        if (carrefourStoreCode != null && !carrefourStoreCode.isEmpty()) branches.carrefourPostal(carrefourStoreCode);
        if (mercadonaStoreCode != null && !mercadonaStoreCode.isEmpty()) {
            warehouseService.forPostalCode(CatalogService.DEFAULT_STORE, branches.mercadonaPostal(mercadonaStoreCode));
        }
        if (lidlStoreCode != null && !lidlStoreCode.isEmpty()
                && lidlStores.directory().stream().noneMatch(s -> s.code().equals(lidlStoreCode))) {
            throw new BadRequestException("Unknown Lidl store");
        }
        if (displayName != null) {
            user.setDisplayName(displayName.trim());
        }
        if (postalCode != null && !postalCode.equals(user.getPostalCode())) {
            // Valida que la tienda reparta ahí y lanza la descarga del catálogo del almacén si es la primera vez
            warehouseService.forPostalCode(CatalogService.DEFAULT_STORE, postalCode);
            user.setPostalCode(postalCode);
        }
        if (lidlStoreCode != null) {
            user.setLidlStoreCode(lidlStoreCode.isEmpty() ? null : lidlStoreCode);
            warehouseService.lidlFor(ShoppingZone.profile(user));
        }
        if (mercadonaStoreCode != null) {
            user.setMercadonaStoreCode(mercadonaStoreCode.isEmpty() ? null : mercadonaStoreCode);
        }
        if (diaStoreCode != null) user.setDiaStoreCode(diaStoreCode.isEmpty() ? null : diaStoreCode);
        if (carrefourStoreCode != null) user.setCarrefourStoreCode(carrefourStoreCode.isEmpty() ? null : carrefourStoreCode);
        return users.save(user);
    }

    public void setDeviceToken(User user, String token) {
        user.setDeviceToken(token);
        users.save(user);
    }

    public void lockForIntegration(User user) {
        users.lockForIntegration(user.getId())
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));
    }
}
