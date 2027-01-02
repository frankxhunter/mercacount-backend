-- No podemos reconstruir aportaciones pasadas a partir de artículos ya borrados.
ALTER TABLE users ADD COLUMN has_created_list boolean NOT NULL DEFAULT false;
UPDATE users u SET has_created_list = true
WHERE EXISTS (SELECT FROM shopping_lists l WHERE l.created_by = u.id);

ALTER TABLE shopping_lists
    ADD COLUMN first_list boolean,
    ADD COLUMN started boolean NOT NULL DEFAULT false,
    ADD COLUMN shared_at timestamptz,
    ADD COLUMN active_week_2 boolean NOT NULL DEFAULT false,
    ADD COLUMN active_week_4 boolean NOT NULL DEFAULT false;
ALTER TABLE list_members ADD COLUMN contributed boolean NOT NULL DEFAULT false;

CREATE FUNCTION mark_first_list() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    UPDATE users SET has_created_list = true
    WHERE id = NEW.created_by AND NOT has_created_list;
    NEW.first_list := FOUND;
    RETURN NEW;
END;
$$;

CREATE TRIGGER mark_first_list BEFORE INSERT ON shopping_lists
FOR EACH ROW EXECUTE FUNCTION mark_first_list();

-- Las recurrencias automáticas actualizan un artículo existente y no generan INSERT.
CREATE FUNCTION record_shopping_activity() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    created timestamptz;
    activated timestamptz;
    elapsed interval;
BEGIN
    SELECT created_at, shared_at INTO created, activated
    FROM shopping_lists WHERE id = NEW.list_id AND first_list FOR NO KEY UPDATE;
    IF NOT FOUND THEN RETURN NEW; END IF;

    IF activated IS NULL THEN
        IF TG_TABLE_NAME = 'items' AND NEW.created_at < created + interval '168 hours' THEN
            UPDATE list_members SET contributed = true
            WHERE list_id = NEW.list_id AND user_id = NEW.added_by AND NOT contributed;
            IF FOUND THEN
                UPDATE shopping_lists SET started = true,
                    shared_at = CASE WHEN EXISTS (
                        SELECT FROM list_members WHERE list_id = NEW.list_id
                        AND contributed AND user_id <> NEW.added_by
                    ) THEN NEW.created_at END
                WHERE id = NEW.list_id;
            END IF;
        END IF;
        RETURN NEW;
    END IF;

    elapsed := NEW.created_at - activated;
    IF elapsed >= interval '168 hours' AND elapsed < interval '336 hours' THEN
        UPDATE shopping_lists SET active_week_2 = true WHERE id = NEW.list_id AND NOT active_week_2;
    ELSIF elapsed >= interval '504 hours' AND elapsed < interval '672 hours' THEN
        UPDATE shopping_lists SET active_week_4 = true WHERE id = NEW.list_id AND NOT active_week_4;
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER record_item_activity AFTER INSERT ON items
FOR EACH ROW EXECUTE FUNCTION record_shopping_activity();
CREATE TRIGGER record_order_activity AFTER INSERT ON orders
FOR EACH ROW EXECUTE FUNCTION record_shopping_activity();
