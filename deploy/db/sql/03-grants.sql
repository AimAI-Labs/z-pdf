-- 步骤 3/3：迁移后表 DML 授权（纯 SQL 版，适用于 Navicat / DataGrip / DBeaver）
-- 执行位置：启动后端完成 Flyway V1-V6 迁移后，在 zpdf 库中执行

GRANT SELECT ON flyway_schema_history TO zpdf_app;
GRANT SELECT, INSERT, UPDATE ON document TO zpdf_app;
GRANT SELECT, INSERT ON document_version TO zpdf_app;
GRANT SELECT ON document_access, template_revision TO zpdf_app;
GRANT SELECT, INSERT ON audit_event TO zpdf_app;
GRANT SELECT, INSERT, UPDATE ON sign_request TO zpdf_app;
GRANT SELECT, INSERT ON sign_review_evidence TO zpdf_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON pdf_integrity_issue TO zpdf_app;
