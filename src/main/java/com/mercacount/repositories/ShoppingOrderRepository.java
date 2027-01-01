package com.mercacount.repositories;

import com.mercacount.models.ShoppingOrder;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;

import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.util.List;

public interface ShoppingOrderRepository extends JpaRepository<ShoppingOrder, Long> {

    @Modifying
    @Query(value = """
            INSERT INTO receipt_price_stats(week_start, store, samples, differences, signed_cents, absolute_cents)
            VALUES (date_trunc('week', current_date), ?1, 1, CASE WHEN ?2 = 0 THEN 0 ELSE 1 END, ?2, abs(?2))
            ON CONFLICT (week_start, store) DO UPDATE SET samples=receipt_price_stats.samples+1,
              differences=receipt_price_stats.differences+excluded.differences,
              signed_cents=receipt_price_stats.signed_cents+excluded.signed_cents,
              absolute_cents=receipt_price_stats.absolute_cents+excluded.absolute_cents
            """, nativeQuery = true)
    void recordReceiptPrice(String store, int delta);

    interface Payment {
        Long getPayer();
        Long getRecipient();
        long getAmount();
    }

    @Query(value = """
            SELECT payer_id AS payer, recipient_id AS recipient, sum(amount_cents)::bigint AS amount
            FROM balance_payments WHERE list_id = ?1 GROUP BY payer_id, recipient_id
            """, nativeQuery = true)
    List<Payment> payments(Long listId);

    @Modifying
    @Query(value = """
            INSERT INTO balance_payments(list_id, payer_id, recipient_id, amount_cents)
            VALUES (?1, ?2, ?3, ?4)
            """, nativeQuery = true)
    void recordPayment(Long listId, Long payer, Long recipient, long amount);

    @EntityGraph(attributePaths = "lines")
    List<ShoppingOrder> findAllByListIdOrderByPurchaseDateDescCreatedAtDescIdDesc(Long listId);
}
