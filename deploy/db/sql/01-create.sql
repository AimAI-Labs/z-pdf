-- 步骤 1/3：建角色与建库（纯 SQL 版，适用于 Navicat / DataGrip / DBeaver）
-- 执行位置：以超级用户连接维护库 postgres（PostgreSQL 18）
-- 执行前请将下方两处 CHANGE_ME_*_PASSWORD 替换为实际密码

CREATE ROLE zpdf_app LOGIN PASSWORD 'CHANGE_ME_APP_PASSWORD';
CREATE ROLE zpdf_migrator LOGIN PASSWORD 'CHANGE_ME_MIGRATOR_PASSWORD';

CREATE DATABASE zpdf
    OWNER zpdf_migrator
    ENCODING 'UTF8';

REVOKE CONNECT ON DATABASE zpdf FROM PUBLIC;
GRANT CONNECT ON DATABASE zpdf TO zpdf_migrator, zpdf_app;
