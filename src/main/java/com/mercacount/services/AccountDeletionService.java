package com.mercacount.services;

import com.mercacount.exceptions.ResourceNotFoundException;
import com.mercacount.models.User;
import com.mercacount.oauth.ListProposals;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class AccountDeletionService {
    private final JdbcTemplate db;
    private final EntityManager entities;
    private final ShoppingListService lists;
    private final ListProposals proposals;
    private final McpProfileService profiles;
    private final ApplicationEventPublisher events;

    @Transactional
    public void delete(User user) {
        long id = user.getId();
        if (db.queryForList("select id from users where id = ? for update", Long.class, id).isEmpty()) {
            throw new ResourceNotFoundException("User not found");
        }

        var listIds = db.queryForList("""
                select l.id from shopping_lists l join list_members m on m.list_id = l.id
                where m.user_id = ? order by l.id for update of l
                """, Long.class, id);
        for (long listId : listIds) {
            // Freeze the effective shipping split before removing the member.
            db.update("""
                    update orders set shipping_participant_ids = array(
                        select user_id from list_members where list_id = ? order by joined_at, id
                    ) where list_id = ? and shipping_cents > 0 and shipping_participant_ids is null
                    """, listId, listId);
            lists.leave(listId, user);
            events.publishEvent(new MembershipChanged(listId));
        }
        entities.flush();
        proposals.forgetParticipant(id);
        // The remaining personal records and credentials in PostgreSQL cascade with the account.
        db.update("delete from users where id = ?", id);
        profiles.deleteAccountData(user);
    }

    public record MembershipChanged(long listId) {}
}
