import path from "node:path";
import fs from "node:fs";
import tailwindcss from "@tailwindcss/vite";
import react from "@vitejs/plugin-react";
import { loadEnv } from "vite";
import { defineConfig } from "vitest/config";

export default defineConfig(({ mode, command }) => {
  const env = loadEnv(mode, __dirname, "");
  const gatewayUrl = env.VITE_GATEWAY_URL || "http://127.0.0.1:8080";
  if (Boolean(env.HTTPS_CERT_PATH) !== Boolean(env.HTTPS_KEY_PATH)) {
    throw new Error("HTTPS_CERT_PATH and HTTPS_KEY_PATH must be configured together.");
  }
  if (command === "serve" && mode !== "test"
      && (env.VITE_GITHUB_LOGIN_ENABLED === "true" || env.VITE_GOOGLE_LOGIN_ENABLED === "true") && !env.HTTPS_CERT_PATH) {
    throw new Error("OAuth login requires trusted local HTTPS certificates.");
  }
  const https = env.HTTPS_CERT_PATH ? {
    cert: fs.readFileSync(env.HTTPS_CERT_PATH), key: fs.readFileSync(env.HTTPS_KEY_PATH),
  } : undefined;

  return {
    plugins: [react(), tailwindcss()],
    resolve: {
      alias: {
        "@": path.resolve(__dirname, "./src"),
      },
    },
    server: {
      https,
      port: 3000,
      strictPort: true,
      proxy: {
        "/api": {
          target: gatewayUrl,
          changeOrigin: true,
        },
      },
    },
    test: {
      environment: "jsdom",
      globals: true,
      setupFiles: ["./src/test/setup.ts"],
      css: false,
    },
  };
});
