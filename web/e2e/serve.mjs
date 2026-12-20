// Tiny static server for the built site (used by the browser smoke test).
import { createServer } from "node:http";
import { readFile } from "node:fs/promises";
import { extname, join, normalize } from "node:path";
const root = join(process.cwd(), "dist");
const types = { ".html": "text/html", ".js": "text/javascript", ".css": "text/css", ".svg": "image/svg+xml", ".img": "application/octet-stream", ".json": "application/json" };
createServer(async (req, res) => {
  const path = normalize(decodeURIComponent(new URL(req.url, "http://x").pathname)).replace(/^(\.\.[/\\])+/, "");
  const file = path.endsWith("/") ? path + "index.html" : path;
  try { const data = await readFile(join(root, file)); res.writeHead(200, { "content-type": types[extname(file)] ?? "application/octet-stream" }); res.end(data); }
  catch { res.writeHead(404); res.end("not found"); }
}).listen(4173, "127.0.0.1", () => console.log("serving on 4173"));
