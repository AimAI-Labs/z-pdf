import vue from "@vitejs/plugin-vue";
import { defineConfig, lazyPlugins } from "vite-plus";

export default defineConfig({
  plugins: lazyPlugins(() => [vue()]),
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
      "/oauth2": "http://127.0.0.1:8080",
      "/login/oauth2": "http://127.0.0.1:8080",
    },
  },
});
