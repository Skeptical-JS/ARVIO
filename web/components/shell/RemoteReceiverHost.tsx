"use client";
// Phone remote control (web/docs/REMOTE-CONTROL.md): with the server's shared
// account on, this tab listens for the ARVIO Android app's commands. Transport
// commands go to the open player (lib/playerCommands); "Play on" opens the
// title here and plays it in the browser player.

import { useEffect, useRef, useState } from "react";
import { useAppPick, authClient } from "@/lib/store";
import { config, selfhostAccountSync } from "@/lib/config";
import { useTranslation } from "@/lib/i18n";
import { kidsLevelOf } from "@/lib/kids";
import { isAllowedForProfile } from "@/lib/kidsGate";
import { requestRemotePlayOnOpen } from "@/lib/playIntent";
import { dispatchPlayerTransport, readPlayerSnapshot, subscribePlayerSnapshot } from "@/lib/playerCommands";
import { planPlayMedia, type PlayMediaCommand } from "@/lib/remote/commands";
import { REMOTE_SETTINGS_EVENT, remoteControlEnabled, remoteDeviceId, remoteDeviceName, remotePlatform, remoteTabId } from "@/lib/remote/device";
import type { RemoteCommandAck, RemoteCommandEnvelope } from "@/lib/remote/protocol";
import { RemoteReceiver } from "@/lib/remote/receiver";
import { remoteStatusFor } from "@/lib/remote/status";

const PROFILE_SWITCH_WAIT_MS = 5_000;
const CLOSE_WAIT_MS = 2_000;

function useRemoteEnabled() {
  const [enabled, setEnabled] = useState(() => remoteControlEnabled());
  useEffect(() => {
    const update = () => setEnabled(remoteControlEnabled());
    window.addEventListener(REMOTE_SETTINGS_EVENT, update);
    window.addEventListener("storage", update);
    return () => {
      window.removeEventListener(REMOTE_SETTINGS_EVENT, update);
      window.removeEventListener("storage", update);
    };
  }, []);
  return enabled;
}

export function RemoteReceiverHost() {
  const translateUi = useTranslation();
  const store = useAppPick("auth", "view", "profiles", "activeProfile", "selectProfile", "settings", "selected", "activeStream", "closePlayer", "closeDetails", "openDetails", "setToast");
  const storeRef = useRef(store);
  storeRef.current = store;
  const translateRef = useRef(translateUi);
  translateRef.current = translateUi;
  const enabled = useRemoteEnabled();
  const eligible = config.selfHosted && selfhostAccountSync() && Boolean(store.auth) && enabled;

  useEffect(() => {
    if (!eligible) return undefined;
    let name = remoteDeviceName();
    const platform = remotePlatform(typeof navigator !== "undefined" ? navigator.userAgent : "");
    const waitFor = async (done: () => boolean, timeoutMs: number) => {
      const until = Date.now() + timeoutMs;
      while (!done()) {
        if (Date.now() > until) return false;
        await new Promise((resolve) => window.setTimeout(resolve, 50));
      }
      return true;
    };

    const playMedia = async (command: PlayMediaCommand, envelope: RemoteCommandEnvelope): Promise<RemoteCommandAck> => {
      const current = storeRef.current;
      const plan = planPlayMedia({ command, profiles: current.profiles, activeProfile: current.activeProfile, inApp: current.view === "app" });
      if (!plan.ok) return { ok: false, error: plan.error };
      if (plan.switchTo) {
        const target = plan.switchTo;
        await current.selectProfile(target);
        const switched = await waitFor(() => storeRef.current.view === "app" && storeRef.current.activeProfile?.id === target.id, PROFILE_SWITCH_WAIT_MS);
        if (!switched) return { ok: false, error: "failed", message: "profile_switch_failed" };
      }
      const profile = storeRef.current.activeProfile ?? plan.profile;
      if (kidsLevelOf(profile)) {
        const allowed = await isAllowedForProfile(plan.item, profile, storeRef.current.settings.language).catch(() => false);
        if (!allowed) return { ok: false, error: "kids_blocked" };
      }
      // A fresh details view picks the intent up, even for the title already open.
      storeRef.current.closePlayer();
      if (storeRef.current.selected) storeRef.current.closeDetails();
      await waitFor(() => !storeRef.current.activeStream && !storeRef.current.selected, CLOSE_WAIT_MS);
      requestRemotePlayOnOpen(plan.item, { resumeSeconds: plan.resumeSeconds, stream: plan.stream });
      void storeRef.current.openDetails(plan.item).catch(() => undefined);
      const from = envelope.from?.name?.trim();
      storeRef.current.setToast(from ? translateRef.current("Playing from {value0}", { value0: from }) : translateRef.current("Playing from your phone"));
      return { ok: true, mode: plan.mode };
    };

    const receiver = new RemoteReceiver({
      identity: () => ({ deviceId: remoteDeviceId(), tabId: remoteTabId(), name, platform }),
      token: () => authClient.accessToken(),
      refreshToken: () => authClient.refresh(),
      handlers: { enabled: () => remoteControlEnabled(), transport: dispatchPlayerTransport, playMedia },
      status: () => remoteStatusFor(readPlayerSnapshot(), storeRef.current.activeProfile?.name, Date.now()),
      profileId: () => storeRef.current.view === "app" ? storeRef.current.activeProfile?.id ?? null : null,
      active: () => {
        if (readPlayerSnapshot()?.state === "playing") return true;
        return document.visibilityState === "visible" && (typeof document.hasFocus !== "function" || document.hasFocus());
      }
    });
    receiver.start();

    const onActivity = () => receiver.flush();
    const onSettings = () => { name = remoteDeviceName(); receiver.flush(); };
    const unsubscribe = subscribePlayerSnapshot(() => receiver.notify());
    document.addEventListener("visibilitychange", onActivity);
    window.addEventListener("focus", onActivity);
    window.addEventListener("blur", onActivity);
    window.addEventListener(REMOTE_SETTINGS_EVENT, onSettings);
    window.addEventListener("storage", onSettings);
    return () => {
      unsubscribe();
      document.removeEventListener("visibilitychange", onActivity);
      window.removeEventListener("focus", onActivity);
      window.removeEventListener("blur", onActivity);
      window.removeEventListener(REMOTE_SETTINGS_EVENT, onSettings);
      window.removeEventListener("storage", onSettings);
      receiver.stop();
    };
  }, [eligible]);

  return null;
}
