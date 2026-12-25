import { randomBytes, scryptSync } from "node:crypto";
import { constants, copyFileSync, readFileSync, writeFileSync } from "node:fs";
import { createInterface } from "node:readline";
import { Writable } from "node:stream";
import { fileURLToPath } from "node:url";
import { parseEnv } from "node:util";

const template = new URL("../.env.selfhost.example", import.meta.url);
const destination = new URL("../.env.local", import.meta.url);
const command = process.argv[2];
const MIN_PASSWORD_LENGTH = 12;
const HASH_FORMAT = /^scrypt:\d{1,7}:\d{1,2}:\d{1,2}:[A-Za-z0-9_-]{16,}:[A-Za-z0-9_-]{43,}$/;

// Same format and limits as lib/server/siteAuth.ts, which checks it.
function hashPassword(password) {
  const [n, r, p] = [32768, 8, 1];
  const salt = randomBytes(16).toString("base64url");
  const key = scryptSync(password.normalize("NFKC"), salt, 32, { N: n, r, p, maxmem: 128 * 1024 * 1024 });
  return `scrypt:${n}:${r}:${p}:${salt}:${key.toString("base64url")}`;
}

function askPassword(question) {
  // Typed characters are not echoed.
  process.stdout.write(question);
  const output = new Writable({ write(_chunk, _encoding, done) { done(); } });
  const input = createInterface({ input: process.stdin, output, terminal: Boolean(process.stdin.isTTY) });
  return new Promise((resolve) => {
    let answer = "";
    input.once("line", (line) => { answer = line; input.close(); });
    input.once("close", () => { process.stdout.write("\n"); resolve(answer.trim()); });
  });
}

if (command === "setup") {
  try {
    copyFileSync(template, destination, constants.COPYFILE_EXCL);
    console.log(`Created ${fileURLToPath(destination)}. Add your TMDB_API_KEY, then run npm run check:selfhost.`);
  } catch (error) {
    if (error.code !== "EEXIST") throw error;
    console.log(".env.local already exists; nothing was overwritten. Compare it with .env.selfhost.example, then run npm run check:selfhost.");
  }
} else if (command === "password") {
  let file;
  try { file = readFileSync(destination, "utf8"); }
  catch (error) {
    if (error.code !== "ENOENT") throw error;
    console.error("Missing .env.local. Run npm run setup:selfhost first.");
    process.exit(1);
  }
  let password = await askPassword(`New server password (at least ${MIN_PASSWORD_LENGTH} characters), or press Enter to have one made for you: `);
  const generated = !password;
  if (generated) password = randomBytes(18).toString("base64url");
  if (password.length < MIN_PASSWORD_LENGTH || password.length > 1024) {
    console.error(`Use at least ${MIN_PASSWORD_LENGTH} characters. Nothing was changed.`);
    process.exit(1);
  }
  const line = `ARVIO_PASSWORD_HASH=${hashPassword(password)}`;
  const kept = file.split(/\r?\n/).filter((entry) => !/^\s*(export\s+)?ARVIO_PASSWORD_HASH\s*=/.test(entry)).join("\n").trimEnd();
  writeFileSync(destination, `${kept}\n${line}\n`);
  if (generated) console.log(`Your server password is: ${password}\nSave it now; it is not stored anywhere.`);
  console.log("Saved to .env.local as a hash. Restart the server (Docker: docker compose up -d --build --force-recreate). Every browser and phone then has to sign in with the password.");
} else if (command === "check") {
  let file;
  try { file = readFileSync(destination, "utf8"); }
  catch (error) {
    if (error.code !== "ENOENT") throw error;
    console.error("Missing .env.local. Run npm run setup:selfhost first.");
    process.exit(1);
  }
  const env = { ...parseEnv(file), ...process.env };
  const errors = [];
  if (env.NEXT_PUBLIC_SELF_HOSTED !== "true") errors.push("Set NEXT_PUBLIC_SELF_HOSTED=true for an independent installation.");
  if (!/^[a-f0-9]{32}$/i.test(env.TMDB_API_KEY ?? "")) errors.push("Add your TMDB API v3 key (32 hexadecimal characters), not the API read-access bearer token.");
  const traktId = env.NEXT_PUBLIC_TRAKT_CLIENT_ID || env.TRAKT_CLIENT_ID;
  const simklId = env.NEXT_PUBLIC_SIMKL_V2_CLIENT_ID || env.SIMKL_V2_CLIENT_ID;
  if (Boolean(env.TELEGRAM_API_ID || env.NEXT_PUBLIC_TELEGRAM_API_ID) !== Boolean(env.TELEGRAM_API_HASH || env.NEXT_PUBLIC_TELEGRAM_API_HASH)) errors.push("Set both Telegram application credentials, or leave both empty.");
  for (const name of ["NEXT_PUBLIC_TMDB_API_KEY", "NEXT_PUBLIC_TRAKT_CLIENT_SECRET", "NEXT_PUBLIC_SIMKL_CLIENT_SECRET"]) {
    if (env[name]) errors.push(`Remove ${name}: secrets must stay server-side.`);
  }
  if (env.ARVIO_RESOLVER_URL || env.NEXT_PUBLIC_ARVIO_RESOLVER_URL) console.log("Custom resolver configured: check that it is yours and supports the required API.");
  const hash = (env.ARVIO_PASSWORD_HASH ?? "").trim();
  if (hash && !HASH_FORMAT.test(hash)) errors.push("ARVIO_PASSWORD_HASH is not a hash, so nobody can sign in. Run npm run password:selfhost to set it.");
  if (hash) console.log("Password login enabled. Reach it over HTTPS only.");
  if (env.ARVIO_TRUSTED_NETWORK_SYNC === "true") console.log(hash
    ? "Shared account enabled: everyone who signs in with the password gets your profiles and saved credentials."
    : "Shared account enabled without a password: every device that can reach this server gets your profiles and saved credentials without signing in. Keep it on a trusted private network, or run npm run password:selfhost.");
  if (env.ALLOW_PRIVATE_PROXY === "true") console.log("LAN proxy enabled: everyone who can use this server can also reach devices on its network. Do not combine it with public access.");
  console.log(`Trakt: ${traktId ? "configured" : "optional, not configured"}. Simkl: ${simklId ? "configured" : "optional, not configured"}.`);
  if (errors.length) {
    errors.forEach((message) => console.error(message));
    process.exitCode = 1;
  } else {
    console.log("Configuration looks ready. This validates settings, not whether providers accept your keys. Restart Docker after changing credentials; rebuild source installations after changing public build values or mode.");
  }
} else {
  console.error("Usage: node scripts/selfhost.mjs setup|check|password");
  process.exitCode = 1;
}
