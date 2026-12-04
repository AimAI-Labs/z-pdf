-- psql -v runtime_role=zpdf_app -v migration_role=zpdf_migrator
-- Run by the DBA in the approved application database before the first Flyway migration.
\set ON_ERROR_STOP on

REVOKE CREATE ON SCHEMA public FROM PUBLIC;
GRANT USAGE, CREATE ON SCHEMA public TO :"migration_role";
GRANT USAGE ON SCHEMA public TO :"runtime_role";
