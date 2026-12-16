import { NextRequest, NextResponse } from "next/server";
import { REMOTE_LIMITS, REMOTE_PROTOCOL_VERSION } from "@/lib/remote/protocol";
import { accountStore, trustedSyncEnabled } from "@/lib/server/accountSync/store";
import { remoteHub } from "@/lib/server/remote/hub";
import { createSseStream, SSE_HEADERS } from "@/lib/server/remote/sse";
import {
  parseAckBody, parseCommandBody, parseStatusBody, sanitizeName, sanitizePlatform, validId
} from "@/lib/server/remote/validate";

// Remote control relay for a self-hosted server: the Android app (controller) sends
// commands to a browser tab (receiver) through here. Contract: web/docs/REMOTE-CONTROL.md.
export const dynamic = "force-dynamic";
export const runtime = "nodejs";

const headers = { "cache-control": "no-store", "x-content-type-options": "nosniff" };

const reply = (status: number, body: unknown) => NextResponse.json(body, { status, headers });

const STREAMS = new Set(["events", "watch"]);
const METHODS: Record<string, string> = {
  events: "GET", watch: "GET", devices: "GET", status: "POST", ack: "POST", command: "POST"
};

function bearer(request: NextRequest) {
  const match = (request.headers.get("authorization") ?? "").match(/^Bearer\s+(.+)$/i);
  return match ? match[1].trim() : "";
}

/** The JSON object body, "too_large" past the limit (without reading the rest), or null. */
async function readBody(request: NextRequest): Promise<Record<string, unknown> | "too_large" | null> {
  const limit = REMOTE_LIMITS.maxBodyBytes;
  if (Number(request.headers.get("content-length") ?? 0) > limit) return "too_large";
  const chunks: Uint8Array[] = [];
  let size = 0;
  if (request.body) {
    const reader = request.body.getReader();
    for (;;) {
      const { done, value } = await reader.read();
      if (done) break;
      size += value.byteLength;
      if (size > limit) {
        await reader.cancel().catch(() => undefined);
        return "too_large";
      }
      chunks.push(value);
    }
  }
  const bytes = new Uint8Array(size);
  let offset = 0;
  for (const chunk of chunks) { bytes.set(chunk, offset); offset += chunk.byteLength; }
  try {
    const body = JSON.parse(new TextDecoder().decode(bytes)) as unknown;
    return body && typeof body === "object" && !Array.isArray(body) ? body as Record<string, unknown> : null;
  } catch {
    return null;
  }
}

function events(request: NextRequest) {
  const query = new URL(request.url).searchParams;
  const deviceId = query.get("deviceId");
  const tabId = query.get("tabId");
  if (!validId(deviceId) || !validId(tabId)) return reply(400, { error: "invalid_device" });
  const hub = remoteHub();
  const stream = createSseStream(request.signal);
  const name = sanitizeName(query.get("name"));
  const platform = sanitizePlatform(query.get("platform"));
  const connected = hub.connectReceiver({
    deviceId, tabId, ...(name ? { name } : {}), ...(platform ? { platform } : {})
  }, stream.sink);
  if (!connected.ok) {
    stream.sink.close();
    return reply(503, { error: connected.error });
  }
  stream.onClose(() => hub.disconnectReceiver(connected.connection));
  try {
    stream.sink.send("hello", { protocol: REMOTE_PROTOCOL_VERSION, deviceId, tabId });
  } catch { /* closed already: the cleanup above has run */ }
  return new Response(stream.body, { status: 200, headers: SSE_HEADERS });
}

function watch(request: NextRequest) {
  const deviceId = new URL(request.url).searchParams.get("deviceId") || null;
  if (deviceId !== null && !validId(deviceId)) return reply(400, { error: "invalid_device" });
  const stream = createSseStream(request.signal);
  const unsubscribe = remoteHub().watch(deviceId, stream.sink);
  stream.onClose(unsubscribe);
  return new Response(stream.body, { status: 200, headers: SSE_HEADERS });
}

async function handle(request: NextRequest, action: string) {
  if (!trustedSyncEnabled()) return reply(404, { error: "not_found" });
  const method = METHODS[action];
  if (!method) return reply(404, { error: "not_found" });
  if (request.method !== method) return reply(405, { error: "method_not_allowed" });

  // EventSource cannot send headers, so the streams also take the token in the query.
  const token = bearer(request) || (STREAMS.has(action) ? new URL(request.url).searchParams.get("access_token")?.trim() ?? "" : "");
  if (!token || !await accountStore().verify(token, "access")) return reply(401, { error: "unauthorized" });

  const hub = remoteHub();
  if (action === "events") return events(request);
  if (action === "watch") return watch(request);
  if (action === "devices") return reply(200, { devices: hub.listDevices() });

  const body = await readBody(request);
  if (body === "too_large") return reply(413, { error: "payload_too_large" });

  if (action === "status") {
    const parsed = body && parseStatusBody(body);
    if (!parsed) return reply(400, { error: body ? "invalid_status" : "invalid_json" });
    if (!hub.postStatus(parsed)) return reply(503, { error: "too_many_devices" });
    return reply(200, { ok: true });
  }
  if (action === "ack") {
    const parsed = body && parseAckBody(body);
    if (!parsed) return reply(400, { error: body ? "invalid_ack" : "invalid_json" });
    return reply(200, { ok: hub.ack(parsed.commandId, parsed.ack) });
  }
  // command
  const parsed = body && parseCommandBody(body);
  if (!parsed) return reply(400, { error: "invalid_command" });
  const result = await hub.sendCommand(parsed.deviceId, parsed.command, parsed.from);
  if (!result.delivered) return reply(404, { error: result.error });
  return reply(200, { delivered: true, commandId: result.commandId, ack: result.ack });
}

async function route(request: NextRequest, context: { params: Promise<{ action: string }> }) {
  const { action } = await context.params;
  try {
    return await handle(request, action);
  } catch (error) {
    console.error(`remote control: ${action} failed`, error);
    return reply(500, { error: "remote_failed" });
  }
}

export { route as GET, route as POST };
