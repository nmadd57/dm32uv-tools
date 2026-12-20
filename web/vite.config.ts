import { defineConfig } from "vitest/config";

// The site is served from the root of its own domain (see public/CNAME).
// JSX is compiled for Preact through the "jsx" and "jsxImportSource" settings in tsconfig.json, so no plugin is needed.
export default defineConfig({
  base: "/",
  build: { target: "es2022", sourcemap: false },
  test: { environment: "node", include: ["test/**/*.test.ts"] },
});
