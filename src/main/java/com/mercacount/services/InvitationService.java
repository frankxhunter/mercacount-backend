package com.mercacount.services;

import com.mercacount.exceptions.BadRequestException;
import com.mercacount.exceptions.ResourceNotFoundException;
import com.mercacount.models.Invitation;
import com.mercacount.models.ShoppingList;
import com.mercacount.models.User;
import com.mercacount.repositories.InvitationRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

@Service
public class InvitationService {

    static final int DEFAULT_VALID_DAYS = 7;
    private static final String ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"; // sin I, O, 0, 1
    private static final int CODE_LENGTH = 10;

    private final InvitationRepository invitations;
    private final ShoppingListService listService;
    private final SecureRandom random = new SecureRandom();

    public InvitationService(InvitationRepository invitations, ShoppingListService listService) {
        this.invitations = invitations;
        this.listService = listService;
    }

    @Transactional
    public Invitation create(Long listId, User user, Integer validDays) {
        ShoppingList list = listService.requireMembership(listId, user);
        Instant now = Instant.now();
        Invitation inv = new Invitation();
        inv.setList(list);
        inv.setCode(generateCode());
        inv.setCreatedBy(user);
        inv.setCreatedAt(now);
        inv.setExpiresAt(now.plus(validDays != null ? validDays : DEFAULT_VALID_DAYS, ChronoUnit.DAYS));
        return invitations.save(inv);
    }

    @Transactional(readOnly = true)
    public List<Invitation> active(Long listId, User user) {
        listService.requireMembership(listId, user);
        return invitations.findByListIdAndRevokedFalseAndExpiresAtAfter(listId, Instant.now());
    }

    @Transactional
    public void revoke(Long listId, Long invitationId, User user) {
        listService.requireMembership(listId, user);
        Invitation inv = invitations.findById(invitationId)
                .filter(i -> i.getList().getId().equals(listId))
                .orElseThrow(() -> new ResourceNotFoundException("Invitation not found"));
        inv.setRevoked(true);
        invitations.save(inv);
    }

    /** Acepta la invitación (el código se puede usar varias veces hasta que caduque o se revoque). */
    @Transactional
    public ShoppingList accept(String code, User user) {
        Invitation inv = invitations.findByCode(code.trim().toUpperCase())
                .orElseThrow(() -> new ResourceNotFoundException("Invitation not found"));
        if (!inv.isUsable(Instant.now())) {
            throw new BadRequestException("The invitation has expired or was revoked");
        }
        ShoppingList list = inv.getList();
        listService.addMember(list, user);
        return list;
    }

    private String generateCode() {
        StringBuilder sb = new StringBuilder(CODE_LENGTH);
        for (int i = 0; i < CODE_LENGTH; i++) {
            sb.append(ALPHABET.charAt(random.nextInt(ALPHABET.length())));
        }
        return sb.toString();
    }
}
