-- Historical entries retain opaque participant IDs after the account row is deleted.
ALTER TABLE items DROP CONSTRAINT items_added_by_fkey;
ALTER TABLE orders DROP CONSTRAINT orders_paid_by_fkey;
ALTER TABLE order_line_participants DROP CONSTRAINT order_line_participants_user_id_fkey;
ALTER TABLE balance_payments DROP CONSTRAINT balance_payments_payer_id_fkey;
ALTER TABLE balance_payments DROP CONSTRAINT balance_payments_recipient_id_fkey;

-- Null denotes the legacy calculation using current members, until an account is deleted.
ALTER TABLE orders ADD COLUMN shipping_participant_ids BIGINT[];
