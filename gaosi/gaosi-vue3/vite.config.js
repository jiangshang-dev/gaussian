import fs from "node:fs";
import { defineConfig } from "vite";
import vue from "@vitejs/plugin-vue";

const SERVER = "http://10.100.77.104:8765";

export default defineConfig({
  plugins: [vue()],
  server: {
    host: true,
    port: 5174,
    strictPort: true,
    https: {
      key: fs.readFileSync(new URL("./certs/key.pem", import.meta.url)),
      cert: fs.readFileSync(new URL("./certs/cert.pem", import.meta.url)),
    },
    proxy: {
      "/api": {
        target: SERVER,
        changeOrigin: true,
      },
    },
  },
});
