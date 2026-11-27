// Gzip the single-file build into the PlatformIO data folder, ready for `pio run -t uploadfs`
// and for the GitHub Release asset `www.html.gz` (OTA web update).
import { createHash } from "node:crypto";
import { mkdirSync, readFileSync, writeFileSync, rmSync, existsSync } from "node:fs";
import { gzipSync } from "node:zlib";
import { dirname, resolve } from "node:path";
import { fileURLToPath } from "node:url";

const root = resolve(dirname(fileURLToPath(import.meta.url)), "..");
const html = readFileSync(resolve(root, "dist-device/index.html"));
const gz = gzipSync(html, { level: 9 });
const version = JSON.parse(readFileSync(resolve(root, "package.json"), "utf8")).version;

const outDir = resolve(root, "../hardware/data/www");
mkdirSync(outDir, { recursive: true });
writeFileSync(resolve(outDir, "index.html.gz"), gz);
writeFileSync(resolve(outDir, "version.txt"), version + "\n");
// The placeholder page would shadow nothing (serveStatic prefers .gz), but remove it to avoid confusion.
if (existsSync(resolve(outDir, "index.html"))) rmSync(resolve(outDir, "index.html"));
writeFileSync(resolve(root, "dist-device/www.html.gz"), gz);

const sha = createHash("sha256").update(gz).digest("hex");
console.log(`device build: ${html.length} B → ${gz.length} B gzipped (sha256 ${sha.slice(0, 12)}…)`);
console.log(`written to ${outDir}/index.html.gz, upload with: cd ../hardware && pio run -t uploadfs`);
