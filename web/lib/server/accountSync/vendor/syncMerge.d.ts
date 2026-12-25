// Types for the copy of netlify-auth-site/netlify/functions/_sync-merge.js.
type Payload = Record<string, unknown>;
export const GLOBAL_MERGE_KEYS: string[];
export function mergeProfileList(storedPayload: Payload, incoming: Payload, cutoffMs?: number): Payload;
export function mergeAccountFields(storedPayload: Payload, incoming: Payload, options?: { baseUpdatedAtMs?: number }): Payload;
export interface ProgressOperation { profileId: string; op: "upsert" | "remove"; [key: string]: unknown }
export function normalizeProgressOperation(body: unknown, now?: number): ProgressOperation;
export function applyProgressOperation(payload: Payload, operation: ProgressOperation): { payload: Payload; applied: boolean; reason?: string };
