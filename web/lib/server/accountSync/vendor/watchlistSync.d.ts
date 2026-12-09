// Types for the copy of netlify-auth-site/netlify/functions/_watchlist-sync.js.
type Payload = Record<string, unknown>;
export function preserveWatchlistChanges(existingSnapshot: { payload?: Payload } | null, incomingPayload: Payload): Payload;
