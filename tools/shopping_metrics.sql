-- Una fila por semana de creación. Los denominadores solo incluyen ventanas completas.
WITH cohort AS (
    SELECT date_trunc('week', created_at AT TIME ZONE 'UTC')::date AS week_utc,
           first_list AND created_at <= now() - interval '168 hours' AS eligible,
           shared_at <= now() - interval '336 hours' AS eligible_w2,
           shared_at <= now() - interval '672 hours' AS eligible_w4,
           started, shared_at, active_week_2, active_week_4,
           (SELECT count(*) FROM orders o WHERE o.list_id = l.id) AS purchases
    FROM shopping_lists l WHERE first_list IS NOT NULL
)
SELECT week_utc, count(*) AS created_lists,
       count(*) FILTER (WHERE purchases >= 2) AS repeat_purchase_lists,
       count(*) FILTER (WHERE eligible) AS eligible_first_lists,
       count(*) FILTER (WHERE eligible AND started AND shared_at IS NULL) AS single_contributor,
       count(*) FILTER (WHERE eligible AND shared_at IS NOT NULL) AS shared,
       count(*) FILTER (WHERE eligible_w2) AS eligible_w2,
       count(*) FILTER (WHERE eligible_w2 AND active_week_2) AS returned_w2,
       count(*) FILTER (WHERE eligible_w4) AS eligible_w4,
       count(*) FILTER (WHERE eligible_w4 AND active_week_4) AS returned_w4
FROM cohort GROUP BY week_utc ORDER BY week_utc;
