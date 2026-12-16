"use client";
// Self-hosted with the shared account: whether the ARVIO Android app may
// control this browser, and the name it lists it under (lib/remote/device.ts).
import { useState } from "react";
import { defaultRemoteName, remoteControlEnabled, savedRemoteDeviceName, setRemoteControlEnabled, setRemoteDeviceName } from "@/lib/remote/device";
import { Group, Row, TextInput, Toggle } from "../ui";

export function RemoteControlGroup() {
  const [enabled, setEnabled] = useState(() => remoteControlEnabled());
  const [name, setName] = useState(() => savedRemoteDeviceName());
  const fallbackName = defaultRemoteName(typeof navigator !== "undefined" ? navigator.userAgent : "");
  return (
    <Group title="Remote control" description="The ARVIO Android app connected to this server can control this browser and play titles on it.">
      <Row id="remote-control" label="Let phones control this browser">
        <Toggle label="Let phones control this browser" value={enabled} onChange={(value) => { setEnabled(value); setRemoteControlEnabled(value); }} />
      </Row>
      <Row id="remote-device-name" label="Name on your phone" hint="How this browser appears in the app's device list.">
        <TextInput label="Name on your phone" value={name} placeholder={fallbackName} onChange={(value) => { setName(value.slice(0, 60)); setRemoteDeviceName(value); }} />
      </Row>
    </Group>
  );
}
