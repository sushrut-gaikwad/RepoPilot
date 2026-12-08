import { defineConfig } from "vite";
import react from "@vitejs/plugin-react";

const backend = "http://localhost:8080";

export default defineConfig({
  plugins: [react()],
  build: {
    // Spring Boot serves classpath:/static; Maven packages target/classes into the jar
    outDir: "../target/classes/static",
    emptyOutDir: true,
    // highlight.js grammars dominate the bundle (~170 KB gzipped); fine for this app
    chunkSizeWarningLimit: 800,
  },
  server: {
    port: 5173,
    proxy: {
      "/api": backend,
      "/oauth2": backend,
      "/login": backend,
    },
  },
});
