-- 步骤 2/3：迁移前 Schema 授权（纯 SQL 版，适用于 Navicat / DataGrip / DBeaver）
-- 执行位置：切换到新建的 zpdf 库执行（须在首次运行 Flyway 迁移之前）

REVOKE CREATE ON SCHEMA public FROM PUBLIC;
GRANT USAGE, CREATE ON SCHEMA public TO zpdf_migrator;
GRANT USAGE ON SCHEMA public TO zpdf_app;
