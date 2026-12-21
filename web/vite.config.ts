import { defineConfig } from "vitest/config";
import { fileURLToPath } from "node:url";

// The site is served from the root of its own domain (see public/CNAME).
// JSX is compiled for Preact through the "jsx" and "jsxImportSource" settings in tsconfig.json, so no plugin is needed.
export default defineConfig({
  base: "/",
  // Two pages: the landing page at "/" (no scripts) and the app at "/app/".
  build: { target: "es2022", sourcemap: false, rollupOptions: { input: { main: fileURLToPath(new URL("./index.html", import.meta.url)), app: fileURLToPath(new URL("./app/index.html", import.meta.url)) } } },
  test: { environment: "node", include: ["test/**/*.test.ts"], testTimeout: 60000 },
});
