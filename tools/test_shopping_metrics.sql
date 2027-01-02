-- Solo para una base desechable vacía con las migraciones aplicadas.
\set ON_ERROR_STOP on
BEGIN;
DO $$ BEGIN
    IF EXISTS (SELECT FROM users) THEN RAISE EXCEPTION 'Expected empty test database'; END IF;
END $$;
INSERT INTO users (id,email,role) SELECT i, i || '@example.invalid','USER' FROM generate_series(1,5) i;
INSERT INTO warehouses (id,store,code) VALUES (1,'mercadona','test');
INSERT INTO products (id,warehouse_id,external_id,name,search_name,unit_price_cents,last_synced_at)
VALUES (1,1,'test','test','test',100,now());

INSERT INTO shopping_lists (id,name,created_by,created_at)
SELECT i,'test',least(i,4),now() - CASE WHEN i = 3 THEN interval '2 days' ELSE interval '35 days' END
FROM generate_series(1,5) i ORDER BY i;
INSERT INTO list_members (list_id,user_id,joined_at)
SELECT id,created_by,created_at FROM shopping_lists
UNION ALL SELECT id,5,created_at FROM shopping_lists;

INSERT INTO items (list_id,product_id,quantity,kind,state,added_by,created_at)
SELECT l.id,1,1,'recurring','active',v.actor,l.created_at + v.delay * interval '1 hour'
FROM (VALUES (1,1,0),(1,1,1),(1,5,2),(2,2,0),(2,5,168),(3,3,0),(3,5,2),
             (4,4,0),(4,5,2),(5,4,0),(5,5,1)) v(id,actor,delay)
JOIN shopping_lists l ON l.id = v.id ORDER BY v.delay;
DELETE FROM items WHERE list_id = 1;
UPDATE items SET state='scheduled' WHERE list_id = 4;
UPDATE items SET state='active' WHERE list_id = 4;
INSERT INTO orders (list_id,paid_by,total_cents,created_at,purchase_date)
SELECT l.id,l.created_by,100,l.created_at + v.delay * interval '1 hour',current_date
FROM (VALUES (1,170),(1,506),(4,338),(4,674),(2,200)) v(id,delay)
JOIN shopping_lists l ON l.id = v.id;

\set report `cat tools/shopping_metrics.sql`
CREATE TEMP TABLE results AS :report
DO $$ BEGIN
    IF (SELECT row(sum(created_lists),sum(repeat_purchase_lists),sum(eligible_first_lists),
                   sum(single_contributor),sum(shared),sum(eligible_w2),sum(returned_w2),
                   sum(eligible_w4),sum(returned_w4)) FROM results)
        IS DISTINCT FROM row(5::numeric,2::numeric,3::numeric,1::numeric,2::numeric,
                             2::numeric,1::numeric,2::numeric,1::numeric)
        OR (SELECT shared_at-created_at FROM shopping_lists WHERE id=1) <> interval '2 hours'
    THEN RAISE EXCEPTION 'Invalid shopping metrics'; END IF;
END $$;
ROLLBACK;
