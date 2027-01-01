# ARVIO desktop app

A Windows app (Electron) for a self-hosted ARVIO server, with offline downloads.
It opens `http://localhost:3000` at first; change this in the tray menu under **Server address**.

```sh
cd web && npm ci          # the offline player reuses the web app's code
cd ../desktop && npm ci
npm start                 # run it
npm test
npm run dist              # installer in desktop/release
```

- `main.js`: window, tray, links, permissions and the offline pages.
- `downloads.js`: download queue, resume and the index of saved titles.
- `src/`: the offline library and player. `build-ui.mjs` bundles them with `web/lib/remux.ts`.
- `preload.js`: what pages may ask the app to do. `web/lib/desktopDownloads.ts` is the other side.
