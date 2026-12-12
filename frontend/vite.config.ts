import { glob, readFile, writeFile } from "node:fs/promises";
import { join } from "node:path";
import { fileURLToPath, URL } from "node:url";
import { gzipSync } from "node:zlib";
import tailwindcss from "@tailwindcss/vite";
import vue from "@vitejs/plugin-vue";
import { defineConfig, lazyPlugins } from "vite-plus";

// 按依赖顺序提取 Monaco 模块，先匹配的组会包含其依赖。
// 同一层中的具体目录放在通配目录之前，避免按字节切开互相依赖的模块。
function monacoChunk(name: string, modules: RegExp) {
  const root = "/monaco-editor/esm/vs/";
  return {
    name: `monaco-${name}`,
    test(id: string) {
      const path = id.replaceAll("\\", "/");
      const start = path.indexOf(root);
      return start >= 0 && modules.test(path.slice(start + root.length));
    },
  };
}

export default defineConfig({
  plugins: lazyPlugins(() => [
    vue(),
    tailwindcss(),
    {
      name: "precompress-static-assets",
      apply: "build",
      async writeBundle({ dir }) {
        if (!dir) return;
        // 同时覆盖 Vite 分块与从 public 复制的离线 PDF.js，原文件保留给不支持 gzip 的客户端。
        const patterns = ["assets/**/*.{js,css}", "vendor/pdfjs/**/*.{js,mjs,css,wasm}"];
        for await (const file of glob(patterns, { cwd: dir })) {
          const path = join(dir, file);
          const bytes = await readFile(path);
          if (bytes.length >= 2048) await writeFile(`${path}.gz`, gzipSync(bytes));
        }
      },
    },
  ]),
  resolve: {
    alias: {
      "@": fileURLToPath(new URL("./src", import.meta.url)),
    },
  },
  build: {
    rolldownOptions: {
      output: {
        codeSplitting: {
          groups: [
            {
              name: "runtime",
              test: /[\\/]node_modules[\\/](?:@vue|vue|vue-router)[\\/]|vite[\\/]preload-helper/,
            },
            { name: "icons", test: /[\\/]@lucide[\\/]vue[\\/]/ },
            { name: "reka", test: /[\\/]reka-ui[\\/]/, tags: ["$initial"] },
            {
              name: "overlays",
              test: /[\\/]reka-ui[\\/]dist[\\/](?:Dialog|AlertDialog|FocusScope|Popper|DismissableLayer)[\\/]/,
            },
            // 将样式保留为单独的懒加载文件，遵循原有层叠顺序。
            monacoChunk("styles", /\.css$/),
            monacoChunk("base", /^base\/(?:common|browser\/(?!ui\/))/),
            monacoChunk("ui", /^base\//),
            monacoChunk("platform", /^platform\//),
            monacoChunk("core", /^editor\/common\/(?:core|config|cursor|languages|diff)\//),
            monacoChunk("model", /^editor\/common\//),
            monacoChunk("view", /^editor\/browser\/(?:view|viewParts|controller)\//),
            monacoChunk("browser", /^editor\/browser\//),
          ],
        },
      },
    },
  },
  fmt: {
    ignorePatterns: ["public/vendor/**"],
  },
  lint: {
    ignorePatterns: ["public/vendor/**"],
  },
  server: {
    host: "127.0.0.1",
    port: 5173,
    proxy: {
      "/api": {
        target: "http://127.0.0.1:8080",
        changeOrigin: true,
      },
    },
  },
});
