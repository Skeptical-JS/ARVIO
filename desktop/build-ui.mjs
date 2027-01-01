// Bundles the offline library. It reuses the player code of the web app (../web/lib), so
// converted audio and subtitles inside MKV files behave the same offline.
import { build } from "esbuild";
import { cpSync, mkdirSync, readFileSync, rmSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const here = dirname(fileURLToPath(import.meta.url));
const web = join(here, "..", "web");
const out = join(here, "ui");
const WORKER = 'new URL("./remux.worker.ts", import.meta.url)';

rmSync(out, { recursive: true, force: true });
mkdirSync(out, { recursive: true });
await build({
  entryPoints: { library: join(here, "src", "library.ts"), "remux.worker": join(web, "lib", "remux.worker.ts") },
  outdir: out, bundle: true, splitting: true, format: "esm", minify: true, target: "chrome140",
  alias: { "@": web }, nodePaths: [join(web, "node_modules")], logLevel: "warning",
  plugins: [{
    name: "worker-url",
    setup(pipeline) {
      pipeline.onLoad({ filter: /[\\/]web[\\/]lib[\\/]remux\.ts$/ }, ({ path }) => {
        const source = readFileSync(path, "utf8");
        if (!source.includes(WORKER)) throw new Error("web/lib/remux.ts starts its worker differently now: update build-ui.mjs");
        return { contents: source.replace(WORKER, '"/remux.worker.js"'), loader: "ts" };
      });
    }
  }]
});
for (const file of ["library.html", "library.css"]) cpSync(join(here, "src", file), join(out, file));
cpSync(join(here, "assets", "icon.png"), join(out, "icon.png"));
