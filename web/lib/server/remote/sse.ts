// A server-sent events response body for the remote control relay.
import type { RemoteSink } from "./hub";

export const SSE_HEADERS = {
  "content-type": "text/event-stream; charset=utf-8",
  // no-transform keeps Next's response compression (and proxies) from buffering the stream.
  "cache-control": "no-store, no-transform",
  "x-accel-buffering": "no",
  "x-content-type-options": "nosniff"
} as const;

/** A reader that falls this far behind is treated as gone. */
const MAX_QUEUED_BYTES = 1024 * 1024;

export interface SseStream {
  readonly body: ReadableStream<Uint8Array>;
  readonly sink: RemoteSink;
  /** Runs once when the stream ends for any reason: closed here, cancelled by the reader, or aborted. */
  onClose(run: () => void): void;
}

export function createSseStream(signal?: AbortSignal): SseStream {
  const encoder = new TextEncoder();
  let controller: ReadableStreamDefaultController<Uint8Array> | null = null;
  let closed = false;
  const listeners: Array<() => void> = [];

  const finish = () => {
    if (closed) return;
    closed = true;
    signal?.removeEventListener("abort", abort);
    for (const run of listeners.splice(0)) {
      try { run(); } catch (error) { console.error("remote control: stream cleanup failed", error); }
    }
  };
  const close = () => {
    if (closed) return;
    try { controller?.close(); } catch { /* reader already gone */ }
    finish();
  };
  const abort = () => close();

  const write = (text: string) => {
    if (closed || !controller) throw new Error("stream_closed");
    if ((controller.desiredSize ?? 0) < -MAX_QUEUED_BYTES) {
      close();
      throw new Error("stream_backlogged");
    }
    controller.enqueue(encoder.encode(text));
  };

  const body = new ReadableStream<Uint8Array>({
    start(created) { controller = created; },
    cancel() { finish(); }
  }, { highWaterMark: 64 * 1024, size: (chunk) => chunk.byteLength });

  const sink: RemoteSink = {
    send(event, data) {
      // JSON.stringify never emits a raw newline, so the data fits on one `data:` line.
      write(`event: ${event}\ndata: ${JSON.stringify(data)}\n\n`);
    },
    comment(text) { write(`: ${text.replace(/[\r\n]+/g, " ")}\n\n`); },
    close
  };

  if (signal?.aborted) close();
  else signal?.addEventListener("abort", abort, { once: true });

  return {
    body,
    sink,
    onClose(run) {
      if (closed) run();
      else listeners.push(run);
    }
  };
}
