-- Read-only check to run in production before deploying. Nothing here changes data.
-- The first version created this constraint with ACTIVE, CANCELED and TRIAL only, and Hibernate
-- (ddl-auto=update) never changes a constraint that exists. With it, a company that is TRIALING,
-- PAST_DUE or INACTIVE cannot be stored.

-- No rows, or "missing" empty in the application's schema: nothing to do.
SELECT n.nspname AS schema_name, c.conname, pg_get_constraintdef(c.oid) AS definition,
       ARRAY(SELECT s.name FROM unnest(ARRAY['ACTIVE', 'INACTIVE', 'CANCELED', 'PAST_DUE', 'TRIALING']) AS s(name)
             WHERE strpos(pg_get_constraintdef(c.oid), '''' || s.name || '''') = 0) AS missing
FROM pg_constraint c
JOIN pg_class t ON t.oid = c.conrelid
JOIN pg_namespace n ON n.oid = t.relnamespace
WHERE t.relname = 'companies' AND c.contype = 'c'
ORDER BY n.nspname, c.conname;

-- When some are missing, the server drops companies_subscription_status_check by itself as it starts
-- (SubscriptionStatusConstraint) and writes one line in its log. If it could not (no permission, or the
-- table was locked), it writes an error, and this does the same. Change the schema; it is not read-only:
--   ALTER TABLE <schema>.companies DROP CONSTRAINT IF EXISTS companies_subscription_status_check;
