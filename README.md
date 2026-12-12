# ZPDF

English · [简体中文](README.zh-CN.md)

ZPDF is a stateless workbench for inspecting, editing, and signing PDFs and building fillable forms. One Spring Boot JAR serves the web UI and HTTP API, including the bundled PDF.js assets for offline preview. It requires no database or permanent server-side document store.

## Run ZPDF

With Java 25 installed, run `java -jar zpdf-core.jar` and open `http://127.0.0.1:8080/`. On Windows x64, extract the portable ZIP and launch `z-pdf.exe`. The portable package bundles its own Java runtime. The workbench UI is in Simplified Chinese. Both artifacts are produced by the [release workflow](.github/workflows/release.yml).

## What you can do

| Tool | Capabilities |
| --- | --- |
| Document workbench `/#/` | Open or drop a PDF, preview thumbnails and page coordinates, inspect and edit AcroForm fields, and inspect XFA XML and edit template bindings. |
| PDF inspection | Search content-stream events across pages, inspect decoded streams and the COS object tree, browse incremental revisions and optional content groups (OCGs), and export a diagnostic report from preflight and resource profiling. |
| PDF editing | Edit supported page text, extract, rotate, and crop pages, merge PDFs, flatten AcroForm fields, and remove selected metadata, actions, or annotations. |
| Stamping and signatures | Place a mock stamp with an optional self-signed CMS signature, verify PDF signatures, and use an external signing provider when configured. |
| Form composer `/#/composer` | Import controls from AcroForm, XFA, page layouts, or tables. Arrange them on a multi-page canvas, save reusable controls locally, and export a fillable AcroForm PDF. |
| Base64 tool `/#/?tool=base64` | Convert between PDF and Base64 or Data URLs in the browser, up to 8 MiB of PDF data. |

## File handling

- **Browser.** The workbench keeps open PDF bytes and unsaved edits in page memory. The composer saves project folders and reusable control metadata in IndexedDB. UI preferences such as theme and sidebar width use `localStorage`. Base64 conversion runs entirely in the browser.
- **Server.** Request-scoped PDF workspaces are deleted when processing completes. The optional SHA-256 disk cache can retain PDFs and recent-file metadata, including filenames, for deduplication and quick reopen. It defaults to a 24-hour TTL and a 512 MiB cap. Application defaults enable it. The supplied Docker Compose configuration disables it. Set `APP_CACHE_ENABLED=false` to disable it explicitly.

## Local development

The frontend uses Vue 3.5, TypeScript 5.9, Vite+ 1.9, Reka UI, Tailwind CSS 4, and bundled PDF.js 6.5.438. The backend uses Java 25, Spring Boot 4.2.0, and iText 9.8.1. The exact development toolchain is pinned in [mise.toml](mise.toml).

From the repository root, install the tools and dependencies and prepare the PDF.js assets.

```sh
mise trust
mise install --locked --jobs 1
mise exec -- pnpm install --frozen-lockfile --strict-peer-dependencies
mise exec -- pnpm prepare:pdfjs
```

In a restricted network, set `PDFJS_ARCHIVE_PATH` to a local archive or `PDFJS_DOWNLOAD_URL` to a mirror of the pinned archive. The asset script checks its SHA-256 checksum. For local server settings, copy the [configuration example](backend/src/main/resources/application-local.yml.example) to `application-local.yml` in the same directory. The distribution build excludes this file.

On Windows, run `.\dev.ps1` from the repository root to start both services. For a manual start, run the backend from `backend/` and the frontend from the repository root in separate terminals.

```sh
# Backend (in backend/)
mise exec -- mvnd spring-boot:run

# Frontend (in the repository root)
mise exec -- pnpm dev:frontend
```

Open `http://127.0.0.1:5173/` for the workbench. The frontend proxies `/api` to `http://127.0.0.1:8080`. The backend readiness probe is `/actuator/health/readiness`.

## HTTP API

Endpoints are under `/api/v1`. Default upload limits are 25 MiB per PDF and 150 pages. Single-PDF workbench POST endpoints accept multipart `file` or, when caching is enabled, `cacheKey`. Merge takes multiple `files`. Composer parse accepts an uploaded `file` and optional `mode` (`AUTO` or `TABLE_CELLS`). Composer export accepts JSON and supports up to 50 pages and 500 controls.

| Operation | Endpoints |
| --- | --- |
| Inspect document, fields, and XFA | `POST /pdf/inspect`, `POST /pdf/xfa` |
| Inspect streams, revisions, and objects | `POST /pdf/stream`, `POST /pdf/raw-stream`, `POST /pdf/layers`, `POST /pdf/cos/root`, `POST /pdf/cos/node` |
| Audit resources and preflight | `POST /pdf/resources`, `POST /pdf/preflight` |
| Edit and transform | `POST /pdf/edit`, `POST /pdf/xfa/template`, `POST /pdf/text-edit`, `POST /pdf/transform` |
| Operate on pages and merge PDFs | `POST /pdf/pages/operate`, `POST /pdf/pages/merge` |
| Stamp, sign, and verify | `POST /pdf/mock-stamp`, `POST /pdf/sign`, `POST /pdf/verify` |
| Reopen cached PDFs | `GET /pdf/recent`, `GET /pdf/cache/{cacheKey}` |
| Parse a template and export a form | `POST /composer/parse`, `POST /composer/export` |
| Check capabilities and open the cache folder on local Windows | `GET /system/health`, `POST /system/cache-dir/open` |

See the [PDF controller](backend/src/main/java/io/github/aimailabs/zpdf/workbench/PdfController.java), [composer controller](backend/src/main/java/io/github/aimailabs/zpdf/composer/PdfComposerController.java), and [system controller](backend/src/main/java/io/github/aimailabs/zpdf/system/SystemController.java) for request parameters and payloads.

## Configuration

- **Storage.** `APP_TEMP_DIR` and `APP_CACHE_DIR` override the `zpdf-work` and `zpdf-cache` directories under the JVM temporary directory. `APP_CACHE_TTL`, `APP_CACHE_MAX_TOTAL_BYTES`, and `APP_CACHE_CLEANUP_CRON` control cache retention, capacity, and cleanup frequency.
- **Fonts.** Set `APP_PDF_FONT_PATH` to an embeddable TTF or OTF font for Chinese AcroForm field values. Composer export can fall back to iText's `STSong-Light`, then Helvetica.
- **Writing and signing.** `APP_WRITE_ENABLED=false` disables workbench write operations. External signing is off by default. To enable it, configure a matching `SigningGateway` and `SigningVerifier`, then set `APP_SIGNING_ENABLED=true` and `APP_SIGNING_PROVIDER` to the provider key. The server returns an externally signed PDF only after structural checks and a `PASSED` verdict from the configured verifier. Outside the `prod` profile, `APP_SIGNING_PROVIDER=mock` and `APP_SIGNING_MOCK_OUTCOME` support integration testing with simulated outcomes.
- **Local signature verification.** Without an external verifier, the built-in verifier checks cryptographic integrity and local trust offline. `APP_SIGNING_TRUST_STORE_PATH` can add a trust store or certificate. It makes no network OCSP or CRL requests.

## Build and deploy

From the repository root, run the checks and create the distribution JAR. The last command uses a POSIX shell and writes the JAR checksum and release manifest.

```sh
mise exec -- pnpm check:frontend
mise exec -- pnpm typecheck:frontend
mise exec -- pnpm test:frontend
mise exec -- pnpm prepare:pdfjs
mise exec -- pnpm build:frontend
cd backend
mise exec -- mvnd -Pdist "-Dzpdf.build.revision=$(git rev-parse HEAD)" clean verify
cd ..
mise exec -- sh deploy/verify-jar.sh backend/target/zpdf-core.jar backend/target/zpdf-core.release.txt > backend/target/zpdf-core.jar.sha256
```

- **Single JAR.** Run `backend/target/zpdf-core.jar` with Java 25. A [server environment example](deploy/app.env.example) and [systemd unit](deploy/zpdf-core.service) are included.
- **Windows x64.** Run `mise exec -- powershell -NoProfile -File deploy/package-win.ps1` to create a portable ZIP in `dist/win/`. The default package opens the local UI in the default browser on startup. See the [packaging script](deploy/package-win.ps1) for options.

### Docker deployment

Copy [.env.example](.env.example) to `.env`. Both options use the existing `1panel-network` and bind to host loopback on port 8080 by default.

- **Build locally with mirrors.** Run `docker compose up -d --build`. The default [Compose file](docker-compose.yml) builds the [Dockerfile](Dockerfile) using the configured Debian, npm, and Maven mirrors. The environment example also shows how to configure a base image registry, a PDF.js download mirror, and build proxies.
- **Deploy from GHCR.** Set `COMPOSE_FILE=docker-compose.ghcr.yml` in `.env`. Set `ZPDF_VERSION` to a published tag such as `v1.2.3`, then run `docker compose up -d --pull always`. The default image repository is `ghcr.io/aimai-labs/z-pdf`. For a private package, sign in with `docker login ghcr.io` before pulling.

Pushing a Git tag triggers the [release workflow](.github/workflows/release.yml). It publishes the JAR and Windows portable ZIP to GitHub Releases and packages the same verified JAR into a GHCR image with [Dockerfile.ghcr](Dockerfile.ghcr).
