# ZPDF 工作台

PDF 报表工作台以单 JAR 提供同源页面、API 和 PDF.js 预览，复用现有 PG18 专库。系统支持 PDF 导入、授权读取、历史版本、AcroForm 回填和本地 Base64 转换。开发基线见 [开发总纲](docs/00-开发总纲.md) 与 [技术基线](docs/技术基线-v0.12.md)。

## 本地开发

1. 审核 `mise.toml` 和 `mise.lock` 中的制品来源。锁文件覆盖 Linux x64 与 Windows x64。
2. 复制 `backend/src/main/resources/application-local.yml.example` 为 `backend/src/main/resources/application-local.yml`（已被 `.gitignore` 忽略且在 `-Pdist` 发布打包时排除，不会提交或打入 JAR），按本机 PG18 具名隔离库填写数据源和 Flyway 迁移账号（运行角色与迁移角色须为不同账户，指向同一专库）。
3. 在 `application-local.yml` 中配置本地独立存储目录 `app.storage.dir` 以及开发账号 `app.dev.username` / `app.dev.password`（亦可通过环境变量 `SPRING_DATASOURCE_*`、`APP_STORAGE_DIR`、`APP_DEV_USERNAME`、`APP_DEV_PASSWORD` 覆盖）。未指定 `SPRING_PROFILES_ACTIVE` 时默认激活 `local`；生产环境通过 `SPRING_PROFILES_ACTIVE=prod` 加载 `application-prod.yml` 并使用经批准的 OIDC 身份提供方。
4. 在仓库根目录准备依赖与 PDF.js。内网可设置 `PDFJS_ARCHIVE_PATH` 或 `PDFJS_DOWNLOAD_URL` 使用批准的制品，同样执行归档 SHA-256 检查。

```sh
mise trust
mise install --locked --jobs 1
mise exec -- pnpm install --frozen-lockfile --strict-peer-dependencies
mise exec -- pnpm prepare:pdfjs
```

在 `backend/` 运行 `mise exec -- mvnd spring-boot:run`，另开终端回到仓库根运行 `mise exec -- pnpm dev:frontend`。系统健康入口为 `/actuator/health/readiness`。本地 Base64 工具可直接用浏览器处理 8 MiB 以下的 PDF。

## 数据库初始化（PostgreSQL 18）

表结构由 Flyway（`V1`–`V6`）在后端首次启动时自动创建。初始化脚本统一放在 `deploy/db/` 下，按使用方式提供两套等价版本（请将 `CHANGE_ME_*_PASSWORD` 替换为实际密码，并与 `application-local.yml` 或 `app.env` 保持一致）：

### 方式一：纯 SQL 版（适用于 Navicat / DataGrip / DBeaver）

按顺序在客户端打开或复制执行，不含 `psql` 专属语法：

1. 连接维护库 `postgres`，执行 [01-create.sql](deploy/db/sql/01-create.sql)（建角色与建库）。
2. 切换到新建的 `zpdf` 库，执行 [02-bootstrap.sql](deploy/db/sql/02-bootstrap.sql)（迁移前 Schema 授权）。
3. 启动一次后端完成 Flyway `V1`–`V6` 迁移后，在 `zpdf` 库执行 [03-grants.sql](deploy/db/sql/03-grants.sql)（授予运行角色表 DML 权限）。

### 方式二：`psql` 参数化版（适用于命令行 / 进入 PG 容器内执行）

使用 `deploy/db/psql/` 下的脚本，支持 `-v` 传入自定义库名、角色名与密码：

- **进入 PG 容器内执行**（将 `deploy/db/psql` 挂载或拷入容器后）：

```sh
# 1. 建角色与建库（连接 postgres 库）
psql -U postgres -d postgres \
  -v db_name=zpdf \
  -v runtime_role=zpdf_app \
  -v migration_role=zpdf_migrator \
  -v runtime_password=CHANGE_ME_APP_PASSWORD \
  -v migration_password=CHANGE_ME_MIGRATOR_PASSWORD \
  -f deploy/db/psql/01-create.sql

# 2. 迁移前 Schema 授权（连接 zpdf 库）
psql -U postgres -d zpdf \
  -v runtime_role=zpdf_app \
  -v migration_role=zpdf_migrator \
  -f deploy/db/psql/02-bootstrap.sql

# 3. 启动后端完成 Flyway V1-V6 迁移后，授予表 DML 权限（连接 zpdf 库）
psql -U postgres -d zpdf \
  -v runtime_role=zpdf_app \
  -f deploy/db/psql/03-grants.sql
```

- **宿主机直接通过 `docker exec` 管道进入容器执行**（无需手动拷贝文件，将 `<pg-container>` 替换为容器名）：

```sh
docker exec -i <pg-container> psql -U postgres -d postgres -v db_name=zpdf -v runtime_role=zpdf_app -v migration_role=zpdf_migrator -v runtime_password=CHANGE_ME_APP_PASSWORD -v migration_password=CHANGE_ME_MIGRATOR_PASSWORD < deploy/db/psql/01-create.sql
docker exec -i <pg-container> psql -U postgres -d zpdf -v runtime_role=zpdf_app -v migration_role=zpdf_migrator < deploy/db/psql/02-bootstrap.sql
# 启动后端完成 Flyway V1-V6 迁移后：
docker exec -i <pg-container> psql -U postgres -d zpdf -v runtime_role=zpdf_app < deploy/db/psql/03-grants.sql
```

## 文档权限与模板

导入者拥有文档查看和编辑权限。其他账号由授权流程为 `document_access` 配置 `READ`、`EDIT`、`SIGN` 或 `VERIFY`。生产身份标识使用单一经批准 OIDC issuer 的 `sub`。运行角色只能读取 ACL 与模板登记，角色权限示例见 [03-grants.sql](deploy/db/sql/03-grants.sql)（或 `psql` 版 [03-grants.sql](deploy/db/psql/03-grants.sql)）。

首次迁移由 DBA 先建库与角色、执行 schema 授权并运行 Flyway，迁移后再授予运行角色所需的表权限。生产就绪探针同时检查数据库、已迁移 schema、当前存储和组织登录配置。 纯 SQL：[01-create](deploy/db/sql/01-create.sql) · [02-bootstrap](deploy/db/sql/02-bootstrap.sql) · [03-grants](deploy/db/sql/03-grants.sql) ｜ `psql` 脚本：[01-create](deploy/db/psql/01-create.sql) · [02-bootstrap](deploy/db/psql/02-bootstrap.sql) · [03-grants](deploy/db/psql/03-grants.sql)

AcroForm 的中文外观需要通过 `APP_PDF_FONT_PATH` 指向经批准可嵌入的 TTF 或 OTF。供应字体需覆盖实际要填的字符。

普通 PDF 导入时可提供候选模板编号和版次。现有批准流程向 `template_revision` 登记 `mapping`，至少包含一个可验证的内容锚点：

```json
{
  "anchors": [{ "pageIndex": 0, "rect": [50, 740, 240, 762], "expected": "合成报表 R1" }],
  "fields": [{ "name": "report.period", "pageIndex": 0, "rect": [50, 705, 260, 728] }]
}
```

坐标是 PDF 用户空间的 `[xMin, yMin, xMax, yMax]`，页索引从零开始。只绑定内容锚点唯一匹配的获批版次。生成需另行绑定已部署的 `TemplateGenerator`，映射中的 `generatorKey` 和可编辑字段必须获批。模板版次获批后保留原映射。

## 签章

签章默认关闭。实际平台和指定验签端通过联调后，由部署配置启用对应 `SigningGateway` 和 `SigningVerifier`。未知、隔离和待查请求保留冻结状态，运营按同一请求号跟进。

持有文档 `VERIFY` 权限的人员可在签章面板记录复核工单，并为待处理、结果未知或验签中的原请求重新安排核对。隔离状态可记录证据，仍保持冻结。

隔离开发环境可配置 `APP_SIGNING_ENABLED=true` 和 `APP_SIGNING_PROVIDER=mock`，通过 `APP_SIGNING_MOCK_OUTCOME` 选择 `TIMEOUT`、`NOT_EXECUTED`、`PENDING_THEN_NOT_EXECUTED` 或 `UNVERIFIED_RESULT`。模拟适配器在生产 profile 下不可用，且不发布验签通过版本。

## 单 JAR 发布

```sh
mise exec -- pnpm prepare:pdfjs
mise exec -- pnpm build:frontend
cd backend
mise exec -- mvnd -Pdist "-Dzpdf.build.revision=$(git rev-parse HEAD)" clean verify
cd ..
mise exec -- deploy/verify-jar.sh backend/target/zpdf-core.jar backend/target/zpdf-core.release.txt > backend/target/zpdf-core.jar.sha256
```

产物为 `backend/target/zpdf-core.jar`，同目录的摘要和发布清单用于核对版本、迁移和内置依赖。获批部署使用 [环境变量样例](deploy/app.env.example) 和 [systemd 配置](deploy/zpdf-core.service)。备份以 PG 专库和文件目录的同一恢复点为单位。 [备份与恢复手册](deploy/backup-restore.md)
