-- psql -v runtime_role=zpdf_app -v migration_role=zpdf_migrator
-- Run as the DBA in the approved application database after its migration succeeds.
\set ON_ERROR_STOP on

REVOKE CREATE ON SCHEMA public FROM PUBLIC;
GRANT USAGE, CREATE ON SCHEMA public TO :"migration_role";
GRANT USAGE ON SCHEMA public TO :"runtime_role";
GRANT SELECT, INSERT, UPDATE ON document TO :"runtime_role";
GRANT SELECT, INSERT ON document_version TO :"runtime_role";
GRANT SELECT ON document_access, template_revision TO :"runtime_role";
GRANT SELECT, INSERT ON audit_event TO :"runtime_role";
GRANT SELECT, INSERT, UPDATE ON sign_request TO :"runtime_role";
GRANT SELECT, INSERT ON sign_review_evidence TO :"runtime_role";
GRANT SELECT, INSERT, UPDATE, DELETE ON pdf_integrity_issue TO :"runtime_role";
