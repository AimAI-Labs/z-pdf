# ZPDF 远程部署与 HTTPS

## 1. 选择证书和访问方式

| 部署场景 | 推荐方案 |
| --- | --- |
| 香港或境外服务器，有固定公网 IP，需要用户直接用浏览器访问 | 使用 **Let’s Encrypt 公信 IP 证书**。无需域名，浏览器可正常验证证书。 |
| 中国大陆服务器，尚未备案，需要对公网提供服务 | 先向接入商确认 IP 备案办理方式，完成适用手续后再开放公网访问。如果要立即提供公网服务，可选用香港或境外服务器，再申请公信 IP 证书。 |
| 仅供自己或少量固定人员使用，所有设备均可安装受信任证书 | 使用 **内网或 VPN + 私有 CA 签发的 IP 证书**。访问入口仅允许内网或 VPN 客户端。 |

Let’s Encrypt 的 IP 证书有效期为 **160 小时**，需要自动续签并在续签后重载 Nginx。中国大陆的非经营性互联网信息服务备案规定也覆盖仅通过公网 IP 访问的网站，证书签发与备案是两件事。 [Let’s Encrypt 证书配置](https://letsencrypt.org/docs/profiles/) · [工信部备案管理办法](https://wap.miit.gov.cn/zcfg/xxtxl/art/2024/art_7e48434c08c24131b4b7eecfca5b2b6c.html) · [阿里云备案要求](https://help.aliyun.com/zh/icp-filing/basic-icp-service/product-overview/icp-filing-requirements-for-a-regular-website)

本文以 **Ubuntu 24.04、固定 IPv4、Nginx 与 ZPDF 同机**为例。将 `203.0.113.10` 换成实际公网 IP，将 `ubuntu` 换成部署账号。

```text
浏览器 ── HTTPS / TCP 443 ──> Nginx ── HTTP / 127.0.0.1:8080 ──> ZPDF 单 JAR
```

页面、PDF.js 资源和 API 同源。PDF 上传和返回结果在浏览器与远程服务器之间经 HTTPS 加密。Nginx 在服务器内终止 TLS，并经本机回环将请求交给 Java。如果要求 TLS 一直保持到 Java 进程，或将 Nginx 与应用部署到不同服务器，需给 Spring Boot 配置 HTTPS，并让 Nginx 验证上游证书。

使用 Docker Compose 部署时，从第 5 节开始。该方案沿用第 3 节的证书签发和续签流程。

## 2. 构建并启动单 JAR

在构建机的仓库根目录使用 Bash 执行以下命令。也可下载 GitHub Actions **Build workbench** 生成的 Linux 构建产物。

```bash
mise trust
mise install --locked --jobs 1
mise exec -- pnpm install --frozen-lockfile --strict-peer-dependencies
mise exec -- pnpm prepare:pdfjs
mise exec -- pnpm build:frontend
(
  cd backend
  mise exec -- mvnd -Dmvnd.threads=1 test
  mise exec -- mvnd -Dmvnd.threads=1 -Pdist -DskipTests "-Dzpdf.build.revision=$(git rev-parse HEAD)" clean verify
)
mise exec -- deploy/verify-jar.sh \
  backend/target/zpdf-core.jar backend/target/zpdf-core.release.txt \
  > backend/target/zpdf-core.jar.sha256
```

将 JAR、校验文件和仓库自带的部署配置复制到服务器。

```bash
ssh ubuntu@203.0.113.10 'mkdir -p ~/zpdf-release'
scp backend/target/zpdf-core.jar backend/target/zpdf-core.jar.sha256 \
  deploy/zpdf-core.service deploy/app.env.example \
  ubuntu@203.0.113.10:~/zpdf-release/
```

在服务器按 Adoptium 指南添加 APT 软件源，再安装运行依赖。仓库的 systemd 单元使用 `/usr/bin/java`，确认该路径对应 Java 25。 [Adoptium Linux 安装指南](https://adoptium.net/installation/linux)

```bash
sudo apt update
sudo apt install -y temurin-25-jdk nginx curl
/usr/bin/java -version

cd ~/zpdf-release
awk 'NR == 1 { print $1 "  zpdf-core.jar" }' zpdf-core.jar.sha256 | sha256sum --check
```

看到 `zpdf-core.jar: OK` 后继续。以下命令用于首次部署。

```bash
getent passwd zpdf >/dev/null || \
  sudo useradd --system --user-group --no-create-home \
    --shell /usr/sbin/nologin zpdf

sudo install -d -o root -g root -m 0755 /opt/zpdf-core
sudo install -d -o root -g root -m 0750 /etc/zpdf-core
sudo install -o root -g root -m 0644 zpdf-core.jar /opt/zpdf-core/zpdf-core.jar
sudo install -o root -g root -m 0600 app.env.example /etc/zpdf-core/app.env
sudo install -o root -g root -m 0644 zpdf-core.service \
  /etc/systemd/system/zpdf-core.service

sudo systemctl daemon-reload
sudo systemctl enable --now zpdf-core
curl -fsS http://127.0.0.1:8080/actuator/health/readiness
```

环境文件默认启用 `prod`，监听 `127.0.0.1:8080`，签章关闭。保留 `APP_TEMP_DIR` 与 `APP_CACHE_DIR` 为空时，均写入 systemd 单元 `PrivateTmp=true` 隔离的临时目录（服务重启即清空，不跨实例共享）；若指定独立缓存路径，须同步在 `zpdf-core.service` 中添加 `ReadWritePaths=...`（因服务启用了 `ProtectSystem=strict`），或将 `APP_CACHE_ENABLED=false` 关闭磁盘缓存。生产环境部署单 JAR 和配置，无需数据库、独立前端或持久卷。 [项目运维说明](07-部署与运维.md)

## 3. 配置 HTTPS

### 公网方案：签发公信 IP 证书

在云安全组和主机防火墙开放 `80/tcp` 和 `443/tcp`，SSH 仅允许管理来源访问，`8080/tcp` 保持关闭。公网 `80` 只提供 ACME 验证文件，应用页面和上传接口仅在 `443` 提供。

创建 `/etc/nginx/sites-available/zpdf`，写入以下配置。专用新机可移除 `/etc/nginx/sites-enabled/default` 的默认站点链接。

```nginx
server {
    listen 80;
    server_name 203.0.113.10;

    location ^~ /.well-known/acme-challenge/ {
        root /var/www/zpdf-acme;
        try_files $uri =404;
    }

    location / {
        return 404;
    }
}
```

```bash
sudo install -d -m 0755 /var/www/zpdf-acme
sudo ln -s /etc/nginx/sites-available/zpdf /etc/nginx/sites-enabled/zpdf
sudo nginx -t && sudo systemctl reload nginx

sudo apt install -y snapd
sudo snap install --classic certbot
sudo /snap/bin/certbot --version
sudo /snap/bin/certbot certonly \
  --webroot --webroot-path /var/www/zpdf-acme \
  --preferred-profile shortlived \
  --ip-address 203.0.113.10 \
  --cert-name zpdf-ip
```

使用 **Certbot 5.4 或以上版本**完成 IP 地址的 `webroot` 验证。证书和私钥位于 `/etc/letsencrypt/live/zpdf-ip/`。保留公网 `80` 的验证路径供续签使用。 [Let’s Encrypt IP 证书签发指南](https://letsencrypt.org/2026/03/11/shorter-certs-certbot/) · [Certbot 安装指南](https://certbot.eff.org/instructions?os=snap&ws=nginx)

### 内网方案：使用私有 CA

先让客户端通过内网或 VPN 到达服务器，并将 `443/tcp` 限制在允许的来源范围内。此方案从本节开始配置，可跳过公网 `80` 和 Certbot。

在服务器生成私钥和证书签名请求（CSR），把 `10.20.30.40` 换成客户端实际访问的内网或 VPN IP。

```bash
sudo install -d -m 0700 /etc/nginx/zpdf-tls
sudo openssl req -new -newkey rsa:3072 -nodes \
  -keyout /etc/nginx/zpdf-tls/privkey.pem \
  -out /etc/nginx/zpdf-tls/zpdf.csr \
  -subj '/CN=ZPDF' \
  -addext 'subjectAltName=IP:10.20.30.40'
sudo chmod 0600 /etc/nginx/zpdf-tls/privkey.pem
```

让组织的私有 CA 签发服务器证书。若尚无私有 CA，在独立的签发环境建立自签根 CA，再用它签发服务器证书。确认最终证书包含实际访问 IP 的 **IP SAN**，并允许用于 TLS 服务器认证（`serverAuth`）。将服务器证书及中间证书链按顺序保存为 `/etc/nginx/zpdf-tls/fullchain.pem`。通过受控渠道将根证书安装到客户端实际使用的信任库，根 CA 私钥仅保留在签发环境。证书更新后替换服务端证书链并重载 Nginx。

### 配置 HTTPS 反向代理

将以下 `server` 块加入 `/etc/nginx/sites-available/zpdf`。使用私有 CA 时，将 `server_name` 改为实际内网 IP，将两个证书路径改为 `/etc/nginx/zpdf-tls/` 下的同名文件，并通过 `ln -s` 在 `sites-enabled` 中启用站点。

```nginx
server {
    listen 443 ssl;
    server_name 203.0.113.10;

    ssl_certificate     /etc/letsencrypt/live/zpdf-ip/fullchain.pem;
    ssl_certificate_key /etc/letsencrypt/live/zpdf-ip/privkey.pem;
    ssl_protocols TLSv1.2 TLSv1.3;

    client_max_body_size 26m;
    access_log off;

    location ^~ /actuator {
        return 404;
    }

    location / {
        proxy_pass http://127.0.0.1:8080;
        proxy_http_version 1.1;
        proxy_set_header Host $host;
        proxy_set_header X-Forwarded-Proto https;

        proxy_request_buffering off;
        proxy_buffering off;
        proxy_cache off;
    }
}
```

`26m` 对应后端 multipart 请求上限，单个 PDF 上限为 **25 MiB**。关闭代理缓冲，让上传和下载在 Nginx 与 Java 之间流式转发。若公网入口只面向指定人员，按授权范围限制 `443` 的来源，或为整个站点配置身份验证。 [Nginx 代理配置](https://nginx.org/en/docs/http/ngx_http_proxy_module.html) · [Nginx 请求体大小配置](https://nginx.org/en/docs/http/ngx_http_core_module.html#client_max_body_size)

```bash
sudo nginx -t && sudo systemctl reload nginx
```

### 验证公网证书自动续签

安装续签钩子。Certbot 成功更新证书后，钩子会校验配置并让 Nginx 重新加载证书。

```bash
sudo install -d -m 0755 /etc/letsencrypt/renewal-hooks/deploy
sudo tee /etc/letsencrypt/renewal-hooks/deploy/50-reload-nginx >/dev/null <<'EOF'
#!/bin/sh
set -eu
/usr/sbin/nginx -t
/usr/bin/systemctl reload nginx
EOF
sudo chmod 0755 /etc/letsencrypt/renewal-hooks/deploy/50-reload-nginx

systemctl list-timers --all | grep certbot
sudo /snap/bin/certbot renew --cert-name zpdf-ip --dry-run --run-deploy-hooks
```

确认定时器有下一次运行时间，测试续签和重载均成功。为线上实际返回的证书设置到期告警，例如剩余不足 **48 小时**时通知管理员。 [Certbot 续签文档](https://eff-certbot.readthedocs.io/en/stable/using.html#renewing-certificates)

## 4. 上线验收与回滚

从服务器以外的客户端访问 HTTPS 入口。私有 CA 场景使用 VPN 或内网客户端，并先在相应信任库安装根证书。使用无敏感信息的测试文件验证上传。

```bash
curl -fsS https://203.0.113.10/api/v1/system/health

curl -fsS -F 'file=@test.pdf;type=application/pdf' \
  https://203.0.113.10/api/v1/pdf/inspect
```

- 浏览器打开 `https://实际IP/` 时证书验证通过。通过开发者工具确认上传请求使用 `https://`，PDF 可预览，解析请求返回 JSON。
- 公网方案下，用空请求验证 `http://实际IP/api/v1/pdf/inspect` 返回 `404`。从远端连接 `8080/tcp` 应失败。
- 本机访问 `/actuator/health/readiness` 应返回 `UP`。从 HTTPS 入口访问同一路径应返回 `404`。
- 排查问题可运行 `sudo journalctl -u zpdf-core -n 100 --no-pager`。日志禁止记录 PDF 原文、原始文件名、字段值、Base64 或凭据。

升级前保留上一版已校验 JAR 及其校验值。将新 JAR 安装到 `/opt/zpdf-core/` 下的临时文件，在同一目录内重命名为 `zpdf-core.jar`，然后执行 `sudo systemctl restart zpdf-core` 并重复健康检查和 HTTPS 上传验收。验收失败时，用相同步骤恢复上一版 JAR。若该次发布同时修改了 `app.env`，一并恢复与旧版匹配的配置。

## 5. 使用 Docker Compose 分开部署前后端

```text
浏览器 ── HTTPS :443 ──> 主机 Nginx ── HTTP 127.0.0.1:8081 ──> frontend:80
                                                               └─ /api/* ──> backend:8080
```

`frontend` 容器提供静态页面和随构建产物发布的 PDF.js 资源，并将同源 `/api/` 请求转给 Spring Boot。`backend` 只在 Compose 网络内提供服务。主机 Nginx 管理 HTTPS，沿用第 3 节的公网证书或私有 CA 方案。部署主机需安装 Docker Engine 28 或以上版本、Compose 插件、Nginx 和 `curl`。使用具备 Docker 操作权限的部署账号执行下列命令。 [Ubuntu 安装 Docker Engine](https://docs.docker.com/engine/install/ubuntu/) · [Docker 端口发布说明](https://docs.docker.com/engine/network/port-publishing/)

### 5.1 构建并上传发布产物

在构建机的干净检出中，从仓库根目录使用 Bash 执行。后端执行默认 Maven 构建，省略 `-Pdist`，前端资源由 Nginx 镜像单独打包。

```bash
mise trust
mise install --locked --jobs 1
mise exec -- pnpm install --frozen-lockfile --strict-peer-dependencies
mise exec -- pnpm prepare:pdfjs
mise exec -- pnpm build:frontend
mise exec -- mvnd -f backend/pom.xml -DskipTests clean package

release=$(git rev-parse HEAD)
bundle="zpdf-${release}"
mkdir -p "$bundle/frontend/dist" "$bundle/backend"
cp -R frontend/dist/. "$bundle/frontend/dist/"
cp backend/target/zpdf-core.jar "$bundle/backend/zpdf-core.jar"
printf 'ZPDF_RELEASE=%s\n' "$release" > "$bundle/.env"
scp -r "$bundle" ubuntu@203.0.113.10:~/
```

每次发布使用新的目录和镜像标签。若同一提交需要重新发布，为目录和 `.env` 中的 `ZPDF_RELEASE` 加上唯一后缀。将以下四个配置文件保存在服务器上的发布目录中。

`backend/Dockerfile`

```dockerfile
FROM eclipse-temurin:25-jre-noble
WORKDIR /app
COPY zpdf-core.jar ./zpdf-core.jar
USER 10001:10001
ENTRYPOINT ["java", "-jar", "/app/zpdf-core.jar"]
```

`frontend/Dockerfile`

```dockerfile
FROM nginx:stable-alpine
COPY default.conf /etc/nginx/conf.d/default.conf
COPY dist/ /usr/share/nginx/html/
```

`frontend/default.conf`

```nginx
server {
    listen 80;
    root /usr/share/nginx/html;
    index index.html;
    absolute_redirect off;
    client_max_body_size 26m;
    access_log off;

    location ^~ /actuator {
        return 404;
    }

    location ^~ /api/ {
        resolver 127.0.0.11 valid=10s ipv6=off;
        set $backend backend:8080;
        proxy_pass http://$backend;
        proxy_http_version 1.1;
        proxy_set_header Host $host;
        proxy_set_header X-Forwarded-Proto $http_x_forwarded_proto;
        proxy_request_buffering off;
        proxy_buffering off;
        proxy_cache off;
    }

    location ~ \.mjs$ {
        types { application/javascript mjs; }
        try_files $uri =404;
    }

    location / {
        try_files $uri $uri/ =404;
    }
}
```

前端路由使用 URL hash，Nginx 按实际路径提供静态资源。PDF.js 模块和 worker 的 `.mjs` 文件使用 `application/javascript`，供浏览器以模块加载。容器内 Nginx 通过 Docker DNS 解析 `backend`，后端容器重建后会重新解析其地址。 [Compose 网络与服务发现](https://docs.docker.com/compose/how-tos/networking/) · [Nginx MIME 类型配置](https://nginx.org/en/docs/http/ngx_http_core_module.html#types) · [Nginx DNS 解析配置](https://nginx.org/en/docs/http/ngx_http_core_module.html#resolver)

`compose.yaml`

```yaml
name: zpdf
services:
  backend:
    image: zpdf-backend:${ZPDF_RELEASE:?set ZPDF_RELEASE in .env}
    build: ./backend
    restart: unless-stopped
    environment:
      SPRING_PROFILES_ACTIVE: prod
      SERVER_ADDRESS: 0.0.0.0
      APP_CACHE_ENABLED: "false"
    tmpfs:
      - /tmp:size=512m,mode=1777

  frontend:
    image: zpdf-frontend:${ZPDF_RELEASE:?set ZPDF_RELEASE in .env}
    build: ./frontend
    restart: unless-stopped
    depends_on:
      - backend
    ports:
      - "127.0.0.1:8081:80"
```

后端 `prod` 原本只监听容器内回环，`SERVER_ADDRESS` 允许前端容器连接。后端临时工作区和上传临时文件使用容器内 `/tmp`，容量按实际并发和服务器内存调整，并给后端默认的 128 MiB 剩余空间检查留出余量。磁盘缓存默认在本例中关闭。该部署无需数据库或业务存储卷。 [Compose 服务配置](https://docs.docker.com/reference/compose-file/services/)

### 5.2 启动并接入 HTTPS

在服务器进入发布目录后执行以下命令。Compose 先启动依赖服务，首次启动时可能需要等几秒再检查 Java 就绪状态。内网部署将后续验收命令中的 IP 换成实际内网地址。

```bash
docker compose config --quiet
docker compose build --pull
docker compose up -d --no-build --pull never
docker compose ps
docker compose exec -T frontend nginx -t
docker compose exec -T frontend wget -qO- http://backend:8080/actuator/health/readiness
curl -fsS http://127.0.0.1:8081/api/v1/system/health
curl -fsSI http://127.0.0.1:8081/vendor/pdfjs/6.5.438/build/pdf.worker.mjs
```

后端就绪检查应返回 `UP`，PDF.js worker 应返回 `200` 和 `Content-Type: application/javascript`。如升级 PDF.js，将检查路径中的版本号换成本次构建版本。按第 3 节在**主机** Nginx 配置 TLS，将 HTTPS 代理目标由 `http://127.0.0.1:8080` 改成 `http://127.0.0.1:8081`，保留 `26m` 上传上限、流式转发、`X-Forwarded-Proto https` 和 `/actuator` 封锁。使用公网证书时，在主机安装并验证第 3 节的续签钩子。

```bash
sudo nginx -t && sudo systemctl reload nginx
```

按第 4 节从外部客户端验证证书、首页、PDF 预览、解析上传及 `/actuator` 的 `404`。从外部连接 `8080/tcp` 和 `8081/tcp` 都应失败。若从单 JAR 迁移，Compose 版验收通过后可停用旧的 `zpdf-core` systemd 服务。

### 5.3 更新与回滚

升级前保留上一版发布目录和两个本地镜像。进入新的发布目录，使用相同的 Compose 项目名 `zpdf` 和新的 `ZPDF_RELEASE`，重复第 5.2 节的构建、启动和验收。主机 HTTPS 继续转发到 `127.0.0.1:8081`。排查问题可在对应发布目录运行 `docker compose logs --tail=100 frontend backend`。

验收失败时切回上一版发布目录，执行 `docker compose up -d --no-build --pull never`，用该目录 `.env` 指定的原镜像恢复前后端，再重复第 5.2 节的检查。
