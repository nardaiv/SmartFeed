// Copy the cloud build into the Go server's embed folder (backend/internal/web/dist).
import { cpSync, mkdirSync, rmSync, writeFileSync } from "node:fs";
import { dirname, resolve } from "node:path";
import { fileURLToPath } from "node:url";

const root = resolve(dirname(fileURLToPath(import.meta.url)), "..");
const dest = resolve(root, "../backend/internal/web/dist");
rmSync(dest, { recursive: true, force: true });
mkdirSync(dest, { recursive: true });
cpSync(resolve(root, "dist-cloud"), dest, { recursive: true });
writeFileSync(resolve(dest, ".gitkeep"), "");
console.log(`cloud build copied to ${dest}`);
