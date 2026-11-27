// Two builds from one codebase (docs/architecture.md §7):
//   --mode device → dist-device/index.html: ONE self-contained file (JS + CSS inlined), gzipped by
//                   scripts/postbuild-device.mjs into hardware/data/www/index.html.gz (served from LittleFS)
//   --mode cloud  → dist-cloud/: normal multi-file build, embedded into the Go server binary
import { defineConfig, loadEnv } from "vite";
import react from "@vitejs/plugin-react";
import { viteSingleFile } from "vite-plugin-singlefile";

export default defineConfig(({ mode }) => {
  const env = loadEnv(mode, process.cwd(), "");
  const isDevice = mode === "device";
  // During `npm run dev`, proxy API calls to a real feeder (or the Go server in cloud mode).
  const target = isDevice ? env.DEVICE_URL || "http://petfeeder.local" : env.CLOUD_URL || "http://localhost:8080";

  return {
    plugins: [react(), ...(isDevice ? [viteSingleFile()] : [])],
    define: {
      __TARGET__: JSON.stringify(isDevice ? "device" : "cloud"),
      __APP_VERSION__: JSON.stringify(process.env.npm_package_version ?? "0.0.0"),
    },
    build: {
      outDir: isDevice ? "dist-device" : "dist-cloud",
      emptyOutDir: true,
      target: "es2020",
      assetsInlineLimit: isDevice ? 100_000_000 : 4096,
      cssCodeSplit: !isDevice,
    },
    server: {
      proxy: {
        "/api": { target, changeOrigin: true },
        "/ws": { target: target.replace(/^http/, "ws"), ws: true },
      },
    },
  };
});
