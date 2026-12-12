ARG DOCKER_HUB_PREFIX=
FROM ${DOCKER_HUB_PREFIX}node:24-bookworm-slim AS frontend-builder

ARG PNPM_VERSION=12.26.0
ARG APT_MIRROR=mirrors.aliyun.com
ARG NPM_REGISTRY=https://registry.npmmirror.com
ENV NODE_USE_ENV_PROXY=1 \
    NODE_OPTIONS="--max-old-space-size=1024" \
    npm_config_registry="${NPM_REGISTRY:-https://registry.npmjs.org}" \
    COREPACK_NPM_REGISTRY="${NPM_REGISTRY:-https://registry.npmjs.org}" \
    CI=true

WORKDIR /workspace

RUN if [ -n "${APT_MIRROR}" ]; then \
        sed -i "s|deb.debian.org|${APT_MIRROR}|g; s|security.debian.org|${APT_MIRROR}|g" \
            /etc/apt/sources.list.d/debian.sources /etc/apt/sources.list 2>/dev/null || true; \
    fi \
    && apt-get -o Acquire::Retries=3 update \
    && apt-get -o Acquire::Retries=3 install -y --no-install-recommends ca-certificates unzip \
    && rm -rf /var/lib/apt/lists/* \
    && corepack enable \
    && corepack prepare "pnpm@${PNPM_VERSION}" --activate

COPY package.json pnpm-lock.yaml pnpm-workspace.yaml ./
COPY frontend/package.json ./frontend/package.json

RUN --mount=type=cache,id=zpdf-pnpm,target=/root/.local/share/pnpm/store \
    pnpm install --frozen-lockfile --strict-peer-dependencies

COPY frontend/vendor/pdfjs.release.json ./frontend/vendor/pdfjs.release.json
COPY frontend/scripts/fetch-pdfjs.mjs ./frontend/scripts/fetch-pdfjs.mjs

ARG PDFJS_DOWNLOAD_URL
RUN pnpm prepare:pdfjs

COPY frontend/ ./frontend/

RUN pnpm build:frontend

FROM ${DOCKER_HUB_PREFIX}maven:3.9-eclipse-temurin-25 AS backend-builder

ARG ZPDF_BUILD_REVISION=unrecorded
ARG MAVEN_MIRROR_URL=https://maven.aliyun.com/repository/public

WORKDIR /workspace

COPY backend/pom.xml ./backend/pom.xml
COPY backend/src ./backend/src
COPY deploy/verify-jar.sh ./deploy/verify-jar.sh
COPY --from=frontend-builder /workspace/frontend/dist ./frontend/dist

RUN --mount=type=cache,id=zpdf-m2,target=/root/.m2/repository \
    set -eu; \
    mirror_url="${MAVEN_MIRROR_URL:-}"; \
    http_p="${HTTP_PROXY:-${http_proxy:-}}"; \
    https_p="${HTTPS_PROXY:-${https_proxy:-}}"; \
    no_p="${NO_PROXY:-${no_proxy:-}}"; \
    mvn_settings=""; \
    if [ -n "$mirror_url" ] || [ -n "$http_p" ] || [ -n "$https_p" ]; then \
        xml_escape() { printf '%s' "$1" | sed 's/&/\&amp;/g; s/</\&lt;/g; s/>/\&gt;/g'; }; \
        { \
            printf '<settings>\n'; \
            if [ -n "$mirror_url" ]; then \
                printf '  <mirrors>\n    <mirror>\n      <id>custom-central</id>\n      <mirrorOf>central</mirrorOf>\n      <url>%s</url>\n    </mirror>\n  </mirrors>\n' \
                    "$(xml_escape "$mirror_url")"; \
            fi; \
            if [ -n "$http_p" ] || [ -n "$https_p" ]; then \
                [ -z "$http_p" ] && http_p="$https_p"; \
                [ -z "$https_p" ] && https_p="$http_p"; \
                if [ -n "$no_p" ]; then \
                    no_p="${no_p},*.aliyun.com,*.npmmirror.com"; \
                else \
                    no_p="*.aliyun.com,*.npmmirror.com"; \
                fi; \
                non_proxy=$(printf '%s' "$no_p" | tr ',' '|' | sed 's/^\./*./; s/|\./|*./g'); \
                non_proxy_xml=$(xml_escape "$non_proxy"); \
                write_proxy() { \
                    proto="$1"; raw_url="$2"; \
                    stripped="${raw_url#*://}"; \
                    stripped="${stripped%%/*}"; \
                    creds=""; hostport="$stripped"; \
                    case "$stripped" in *@*) creds="${stripped%@*}"; hostport="${stripped##*@}" ;; esac; \
                    host="${hostport%:*}"; port="${hostport##*:}"; \
                    if [ "$host" = "$hostport" ] || [ -z "$port" ]; then \
                        if [ "$proto" = "https" ]; then port=443; else port=80; fi; \
                    fi; \
                    printf '    <proxy>\n      <id>env-%s</id>\n      <active>true</active>\n      <protocol>%s</protocol>\n      <host>%s</host>\n      <port>%s</port>\n' \
                        "$proto" "$proto" "$(xml_escape "$host")" "$(xml_escape "$port")"; \
                    if [ -n "$creds" ]; then \
                        user="${creds%%:*}"; pass=""; \
                        case "$creds" in *:*) pass="${creds#*:}" ;; esac; \
                        printf '      <username>%s</username>\n      <password>%s</password>\n' \
                            "$(xml_escape "$user")" "$(xml_escape "$pass")"; \
                    fi; \
                    if [ -n "$non_proxy_xml" ]; then \
                        printf '      <nonProxyHosts>%s</nonProxyHosts>\n' "$non_proxy_xml"; \
                    fi; \
                    printf '    </proxy>\n'; \
                }; \
                printf '  <proxies>\n'; \
                write_proxy http "$http_p"; \
                write_proxy https "$https_p"; \
                printf '  </proxies>\n'; \
            fi; \
            printf '</settings>\n'; \
        } > /tmp/maven-settings.xml; \
        mvn_settings="-s /tmp/maven-settings.xml"; \
    fi; \
    mvn -f backend/pom.xml ${mvn_settings} -B -Pdist -DskipTests "-Dzpdf.build.revision=${ZPDF_BUILD_REVISION}" clean verify; \
    sh deploy/verify-jar.sh backend/target/zpdf-core.jar; \
    rm -f /tmp/maven-settings.xml

FROM ${DOCKER_HUB_PREFIX}eclipse-temurin:25-jre-noble AS runtime

WORKDIR /app

COPY --from=backend-builder --chown=10001:10001 /workspace/backend/target/zpdf-core.jar /app/zpdf-core.jar

ENV SPRING_PROFILES_ACTIVE=prod \
    SERVER_ADDRESS=0.0.0.0 \
    SERVER_PORT=8080 \
    JAVA_TOOL_OPTIONS="-XX:+UseG1GC -XX:MaxRAMPercentage=65.0"

EXPOSE 8080

USER 10001:10001

ENTRYPOINT ["java", "-jar", "/app/zpdf-core.jar"]
