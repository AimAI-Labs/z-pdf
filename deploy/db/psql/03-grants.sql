-- Step 3/3: Post-migration table DML grants (psql script for CLI / PG container)
-- Run in the application database (e.g. zpdf) after Flyway V1-V6 migrations succeed:
--   psql -U postgres -d zpdf \
--     -v runtime_role=zpdf_app \
--     -f deploy/db/psql/03-grants.sql
\set ON_ERROR_STOP on

GRANT SELECT ON flyway_schema_history TO :"runtime_role";
GRANT SELECT, INSERT, UPDATE ON document TO :"runtime_role";
GRANT SELECT, INSERT ON document_version TO :"runtime_role";
GRANT SELECT ON document_access, template_revision TO :"runtime_role";
GRANT SELECT, INSERT ON audit_event TO :"runtime_role";
GRANT SELECT, INSERT, UPDATE ON sign_request TO :"runtime_role";
GRANT SELECT, INSERT ON sign_review_evidence TO :"runtime_role";
GRANT SELECT, INSERT, UPDATE, DELETE ON pdf_integrity_issue TO :"runtime_role";
