-- Step 1/3: Create roles and application database (psql script for CLI / PG container)
-- Run in maintenance database (e.g. postgres) on PostgreSQL 18 before 02-bootstrap.sql:
--   psql -U postgres -d postgres \
--     -v db_name=zpdf \
--     -v runtime_role=zpdf_app \
--     -v migration_role=zpdf_migrator \
--     -v runtime_password=CHANGE_ME_APP_PASSWORD \
--     -v migration_password=CHANGE_ME_MIGRATOR_PASSWORD \
--     -f deploy/db/psql/01-create.sql
\set ON_ERROR_STOP on

CREATE ROLE :"runtime_role" LOGIN PASSWORD :'runtime_password';
CREATE ROLE :"migration_role" LOGIN PASSWORD :'migration_password';

CREATE DATABASE :"db_name"
    OWNER :"migration_role"
    ENCODING 'UTF8';

REVOKE CONNECT ON DATABASE :"db_name" FROM PUBLIC;
GRANT CONNECT ON DATABASE :"db_name" TO :"migration_role", :"runtime_role";
