// The only link between web pages and the app. main.js checks the sender of every call again.
const { contextBridge, ipcRenderer } = require("electron");

const onChange = listener => {
  const relay = () => listener();
  ipcRenderer.on("downloads:changed", relay);
  return () => ipcRenderer.off("downloads:changed", relay);
};
const shared = { version: 1, list: () => ipcRenderer.invoke("downloads:list"), onChange };

if (location.protocol === "arvio-offline:") {
  contextBridge.exposeInMainWorld("arvioLibrary", {
    ...shared,
    command: (name, id) => ipcRenderer.invoke("downloads:command", name, id),
    progress: (id, position, duration) => ipcRenderer.invoke("downloads:progress", id, position, duration)
  });
} else if (location.protocol.startsWith("http")) {
  contextBridge.exposeInMainWorld("arvioDesktop", {
    ...shared,
    add: job => ipcRenderer.invoke("downloads:add", job),
    openLibrary: () => ipcRenderer.invoke("downloads:open")
  });
}
