// Merge an uploaded account document into the stored one, with the same rules
// as ARVIO Cloud's account-sync-push (netlify-auth-site/netlify/functions).
// Every device uploads the whole document; these merges keep a change another
// device saved between this device's read and its write.
import { mergeAccountFields, mergeProfileList } from "./vendor/syncMerge";
import { preserveWatchlistChanges } from "./vendor/watchlistSync";
import { mergeAddonChanges } from "../../addonChanges";

export type Payload = Record<string, unknown>;
type Snapshot = { payload: Payload } | null;

const TRACKING_V2_FIELDS = [
  "provider", "watchlistReadMode", "continueWatchingReadMode", "watchedReadMode",
  "writeToTrakt", "writeToSimkl", "writeToWeTrakr"
];
const IPTV_FIELDS = ["m3uUrl", "epgUrl", "playlists", "stalkerPortals", "stalkerPortalUrl",
  "stalkerMacAddress", "favoriteGroups", "favoriteChannels", "hiddenGroups", "lockedGroups",
  "groupOrder", "groupOrderSchema", "sortOrder", "channelOrder", "groupNames"];

const has = (value: object, field: string) => Object.prototype.hasOwnProperty.call(value, field);
const isRecord = (value: unknown): value is Payload => Boolean(value) && typeof value === "object" && !Array.isArray(value);

function timestampOf(value: unknown, field: string) {
  const timestamp = Number(isRecord(value) ? value[field] || 0 : 0);
  return Number.isFinite(timestamp) && timestamp > 0 ? timestamp : 0;
}

function copyOptionalField(target: Payload, source: Payload, field: string) {
  if (has(source, field)) target[field] = source[field];
  else delete target[field];
}

function preserveNewerDomain(next: Payload, previous: Payload, incoming: Payload, timestampField: string, fields: string[]) {
  const previousUpdatedAt = timestampOf(previous, timestampField);
  const incomingUpdatedAt = timestampOf(incoming, timestampField);
  if (previousUpdatedAt > incomingUpdatedAt || (previousUpdatedAt > 0 && previousUpdatedAt === incomingUpdatedAt)) {
    for (const field of [...fields, timestampField]) copyOptionalField(next, previous, field);
    return;
  }
  if (previousUpdatedAt === 0 && incomingUpdatedAt === 0) {
    for (const field of fields) {
      if (!has(incoming, field) && has(previous, field)) next[field] = previous[field];
    }
  }
}

function preserveTrackingRouting(existing: Snapshot, incomingPayload: Payload): Payload {
  const previous = existing?.payload?.mdbListSyncByProfile;
  const incoming = incomingPayload.mdbListSyncByProfile;
  if (!isRecord(previous)) return incomingPayload;
  if (!isRecord(incoming)) return { ...incomingPayload, mdbListSyncByProfile: { ...previous } };
  const merged: Payload = { ...incoming };
  for (const [profileId, previousSelection] of Object.entries(previous)) {
    if (!isRecord(previousSelection)) continue;
    const incomingSelection = merged[profileId];
    if (!isRecord(incomingSelection)) {
      merged[profileId] = { ...previousSelection };
      continue;
    }
    const next = { ...incomingSelection };
    preserveNewerDomain(next, previousSelection, incomingSelection, "updatedAt", TRACKING_V2_FIELDS);
    preserveNewerDomain(next, previousSelection, incomingSelection, "simklCredentialUpdatedAt", ["simklAccessToken"]);
    preserveNewerDomain(next, previousSelection, incomingSelection, "mdbListCredentialUpdatedAt",
      ["mdbListApiKey", "mdbListAccessToken", "mdbListRefreshToken", "mdbListTokenExpiresAt"]);
    merged[profileId] = next;
  }
  return { ...incomingPayload, mdbListSyncByProfile: merged };
}

function preserveTraktTokens(existing: Snapshot, incomingPayload: Payload): Payload {
  const previous = existing?.payload?.traktTokens;
  const incoming = incomingPayload.traktTokens;
  if (!isRecord(previous)) return incomingPayload;
  if (!isRecord(incoming)) return { ...incomingPayload, traktTokens: { ...previous } };
  const merged: Payload = { ...incoming };
  for (const [profileId, previousToken] of Object.entries(previous)) {
    if (!isRecord(previousToken)) continue;
    const incomingToken = merged[profileId];
    if (!isRecord(incomingToken)) {
      merged[profileId] = { ...previousToken };
      continue;
    }
    const previousUpdatedAt = timestampOf(previousToken, "updatedAt");
    const incomingUpdatedAt = timestampOf(incomingToken, "updatedAt");
    const incomingHasToken = Boolean(incomingToken.accessToken || incomingToken.access_token);
    const previousHasToken = Boolean(previousToken.accessToken || previousToken.access_token);
    if (previousUpdatedAt > incomingUpdatedAt ||
        (previousUpdatedAt > 0 && previousUpdatedAt === incomingUpdatedAt) ||
        (previousUpdatedAt === 0 && incomingUpdatedAt === 0 && !incomingHasToken && previousHasToken)) {
      merged[profileId] = { ...previousToken };
    }
  }
  return { ...incomingPayload, traktTokens: merged };
}

function preserveIptvFields(existing: Snapshot, incomingPayload: Payload): Payload {
  const previous = existing?.payload;
  if (!isRecord(previous?.iptvByProfile) || !isRecord(previous?.fieldUpdatedAt)) return incomingPayload;
  const profiles: Payload = { ...(isRecord(incomingPayload.iptvByProfile) ? incomingPayload.iptvByProfile : {}) };
  const timestamps: Payload = { ...(isRecord(incomingPayload.fieldUpdatedAt) ? incomingPayload.fieldUpdatedAt : {}) };
  const activeIds = Array.isArray(incomingPayload.profiles)
    ? new Set(incomingPayload.profiles.map((profile) => (isRecord(profile) ? profile.id : undefined))) : null;
  for (const [id, previousState] of Object.entries(previous.iptvByProfile)) {
    if (activeIds && !activeIds.has(id)) continue;
    if (!isRecord(previousState)) continue;
    const next: Payload = { ...(isRecord(profiles[id]) ? profiles[id] as Payload : {}) };
    let changed = false;
    for (const field of IPTV_FIELDS) {
      const key = `i:${id}:${field}`;
      const oldTime = timestampOf(previous.fieldUpdatedAt, key);
      const newTime = timestampOf(timestamps, key);
      if (oldTime > 0 && oldTime >= newTime) {
        copyOptionalField(next, previousState, field);
        timestamps[key] = oldTime;
        changed = true;
      }
    }
    if (changed) profiles[id] = next;
  }
  return { ...incomingPayload, iptvByProfile: profiles, fieldUpdatedAt: timestamps };
}

/**
 * Addon lists only shrink through an explicit removal in `addonChanges`, as on
 * ARVIO Cloud: an addon the stored document has and this upload lacks stays,
 * unless one of the two marks it removed. Stops a stale device wiping the library.
 */
function preserveAddons(stored: Payload, incoming: Payload): Payload {
  const changes = mergeAddonChanges(stored.addonChanges, incoming.addonChanges);
  const idOf = (addon: unknown) => (isRecord(addon) && typeof addon.id === "string" ? addon.id : "");
  const union = (storedList: unknown, incomingList: unknown) => {
    const next = Array.isArray(incomingList) ? incomingList.filter((addon) => !changes[idOf(addon)]?.removed) : [];
    const seen = new Set(next.map(idOf));
    for (const addon of Array.isArray(storedList) ? storedList : []) {
      const id = idOf(addon);
      if (id && !seen.has(id) && !changes[id]?.removed) { next.push(addon); seen.add(id); }
    }
    return next;
  };
  const output: Payload = { ...incoming };
  if (Array.isArray(stored.addons) || Array.isArray(incoming.addons)) output.addons = union(stored.addons, incoming.addons);
  if (isRecord(stored.addonsByProfile) || isRecord(incoming.addonsByProfile)) {
    const storedByProfile = isRecord(stored.addonsByProfile) ? stored.addonsByProfile : {};
    const incomingByProfile = isRecord(incoming.addonsByProfile) ? incoming.addonsByProfile : {};
    const byProfile: Payload = {};
    for (const id of new Set([...Object.keys(storedByProfile), ...Object.keys(incomingByProfile)])) {
      byProfile[id] = union(storedByProfile[id], incomingByProfile[id]);
    }
    output.addonsByProfile = byProfile;
  }
  if (Object.keys(changes).length) output.addonChanges = changes;
  return output;
}

/** The document to store after a device uploads `incoming`, read at `baseUpdatedAtMs`. */
export function mergeIntoStored(stored: Payload | null, incoming: Payload, baseUpdatedAtMs: number): Payload {
  const snapshot = stored ? { payload: stored } : null;
  const domainMerges = (value: Payload) => preserveWatchlistChanges(snapshot,
    preserveIptvFields(snapshot, preserveTraktTokens(snapshot, preserveTrackingRouting(snapshot, value))));
  if (!stored) return domainMerges(incoming);
  try {
    const guarded = preserveAddons(stored, incoming);
    return mergeAccountFields(stored, domainMerges(mergeProfileList(stored, guarded, baseUpdatedAtMs)), { baseUpdatedAtMs });
  } catch (error) {
    // A merge bug must never block a sync: fall back to the domain-only protections.
    console.error("account sync: field merge failed; using domain merges only", error);
    return domainMerges(incoming);
  }
}
