package com.mercacount.services;

import com.mercacount.catalog.BranchDirectory;
import com.mercacount.catalog.LidlStores;
import com.mercacount.models.ShoppingZone;
import com.mercacount.exceptions.BadRequestException;
import com.mercacount.exceptions.ForbiddenException;
import com.mercacount.exceptions.ResourceNotFoundException;
import com.mercacount.models.ListMember;
import com.mercacount.models.ShoppingList;
import com.mercacount.models.User;
import com.mercacount.repositories.ListMemberRepository;
import com.mercacount.repositories.ShoppingListRepository;
import com.mercacount.repositories.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Instant;
import java.util.List;

@Service
@RequiredArgsConstructor
public class ShoppingListService {

    private static final String NOT_FOUND = "List not found";

    private final ShoppingListRepository lists;
    private final ListMemberRepository members;
    private final UserRepository users;

    private final BranchDirectory branches;
    private final LidlStores lidl;

    private ShoppingZone validateZone(ShoppingZone zone) {
        if (zone == null) return null;
        if ("".equals(zone.postalCode()) && zone.lidlStoreCode() == null && zone.mercadonaStoreCode() == null)
            return null;
        if (zone.postalCode() == null || !zone.postalCode().matches("(0[1-9]|[1-4][0-9]|5[0-2])[0-9]{3}"))
            throw new BadRequestException("Invalid postal code");
        if (zone.mercadonaStoreCode() != null) branches.mercadonaPostal(zone.mercadonaStoreCode());
        if (zone.lidlStoreCode() != null && lidl.directory().stream().noneMatch(s -> s.code().equals(zone.lidlStoreCode())))
            throw new BadRequestException("Unknown Lidl store");
        return zone;
    }

    static String validateStore(String store) {
        String value = store.trim().toLowerCase(java.util.Locale.ROOT);
        if (!List.of("mercadona", "lidl", "both").contains(value))
            throw new BadRequestException("Unknown store");
        return value;
    }

    @Transactional
    public ShoppingList create(User user, String name, String defaultStore, String emoji) {
        return create(user, name, defaultStore, emoji, null);
    }

    @Transactional
    public ShoppingList create(User user, String name, String defaultStore, String emoji, ShoppingZone zone) {
        ShoppingList list = new ShoppingList();
        list.setZone(validateZone(zone));
        list.setName(name.trim());
        if (defaultStore != null && !defaultStore.isBlank()) {
            list.setDefaultStore(validateStore(defaultStore));
        }
        // Serializa las altas de una misma cuenta antes de consultar y guardar el emoji.
        User creator = users.findForUpdateById(user.getId())
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));
        list.setEmoji(emoji == null
                ? suggestEmoji(creator, list.getName())
                : ListEmoji.validate(emoji));
        list.setCreatedBy(creator);
        list.setCreatedAt(Instant.now());
        list = lists.save(list);
        addMember(list, user);
        return list;
    }

    @Transactional(readOnly = true)
    public String suggestEmoji(User user, String name) {
        return ListEmoji.suggest(name.trim(), lists.findEmojisByMember(user.getId()));
    }

    @Transactional(readOnly = true)
    public List<ShoppingList> listsOf(User user) {
        return lists.findAllByMember(user.getId());
    }

    public long memberCount(Long listId) {
        return members.countByListId(listId);
    }

    /** Devuelve la lista solo si el usuario es miembro; si no, 404 para no revelar que existe. */
    @Transactional(readOnly = true)
    public ShoppingList requireMembership(Long listId, User user) {
        // Los escritores (incluido el cierre y la reactivación) comparten el bloqueo de la lista.
        if (TransactionSynchronizationManager.isActualTransactionActive() && !TransactionSynchronizationManager.isCurrentTransactionReadOnly())
            lists.lockList(listId);
        ShoppingList list = lists.findById(listId).orElseThrow(() -> new ResourceNotFoundException(NOT_FOUND));
        if (!members.existsByListIdAndUserId(listId, user.getId())) {
            throw new ResourceNotFoundException(NOT_FOUND);
        }
        return list;
    }

    @Transactional
    public ShoppingList update(Long listId, User user, String name, String defaultStore, String emoji) {
        return update(listId, user, name, defaultStore, emoji, null);
    }

    @Transactional
    public ShoppingList update(Long listId, User user, String name, String defaultStore, String emoji, ShoppingZone zone) {
        ShoppingList list = requireMembership(listId, user);
        if (zone != null) list.setZone(validateZone(zone));
        if (name != null) {
            if (name.isBlank()) {
                throw new BadRequestException("Name cannot be blank");
            }
            list.setName(name.trim());
        }
        if (defaultStore != null) {
            String store = validateStore(defaultStore);
            if (!"both".equals(store) && lists.incompatibleItems(listId, store) > 0)
                throw new BadRequestException("List contains products from another store");
            list.setDefaultStore(store);
        }
        if (emoji != null) {
            list.setEmoji(ListEmoji.validate(emoji));
        }
        return lists.save(list);
    }

    @Transactional
    public void delete(Long listId, User user) {
        ShoppingList list = requireMembership(listId, user);
        requireCreator(list, user, "Only the creator can delete the list");
        lists.delete(list); // miembros e invitaciones se borran en cascada (BD)
    }

    @Transactional(readOnly = true)
    public List<ListMember> members(Long listId, User user) {
        requireMembership(listId, user);
        return members.findAllByList(listId);
    }

    /** Añade un miembro; si ya lo era no hace nada. */
    @Transactional
    public ListMember addMember(ShoppingList list, User user) {
        return members.findByListIdAndUserId(list.getId(), user.getId()).orElseGet(() -> {
            ListMember m = new ListMember();
            m.setList(list);
            m.setUser(user);
            m.setJoinedAt(Instant.now());
            return members.save(m);
        });
    }

    @Transactional
    public void removeMember(Long listId, User requester, Long targetUserId) {
        ShoppingList list = requireMembership(listId, requester);
        requireCreator(list, requester, "Only the creator can remove members");
        if (targetUserId.equals(requester.getId())) {
            throw new BadRequestException("Use leave to abandon the list");
        }
        ListMember target = members.findByListIdAndUserId(listId, targetUserId)
                .orElseThrow(() -> new ResourceNotFoundException("Member not found"));
        members.delete(target);
    }

    /** Salir de la lista. Si era el último miembro se borra la lista; si era el creador, pasa al miembro más antiguo. */
    @Transactional
    public void leave(Long listId, User user) {
        lists.lockList(listId);
        ListMember me = members.findByListIdAndUserId(listId, user.getId())
                .orElseThrow(() -> new ResourceNotFoundException(NOT_FOUND));
        ShoppingList list = me.getList();
        members.delete(me);

        List<ListMember> rest = members.findAllByList(listId);
        if (rest.isEmpty()) {
            lists.delete(list);
        } else if (list.getCreatedBy().getId() == user.getId()) {
            list.setCreatedBy(rest.get(0).getUser());
            lists.save(list);
        }
    }

    private void requireCreator(ShoppingList list, User user, String message) {
        if (list.getCreatedBy().getId() != user.getId()) {
            throw new ForbiddenException(message);
        }
    }
}
