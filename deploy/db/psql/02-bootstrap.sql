-- Step 2/3: Pre-migration schema grants (psql script for CLI / PG container)
-- Run in the application database (e.g. zpdf) before the first Flyway migration:
--   psql -U postgres -d zpdf \
--     -v runtime_role=zpdf_app \
--     -v migration_role=zpdf_migrator \
--     -f deploy/db/psql/02-bootstrap.sql
\set ON_ERROR_STOP on

REVOKE CREATE ON SCHEMA public FROM PUBLIC;
GRANT USAGE, CREATE ON SCHEMA public TO :"migration_role";
GRANT USAGE ON SCHEMA public TO :"runtime_role";
