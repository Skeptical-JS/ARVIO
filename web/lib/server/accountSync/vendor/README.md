These two files are copies (identical apart from line endings) of the hosted ARVIO Cloud merge rules in
`netlify-auth-site/netlify/functions/` (`_sync-merge.js`, `_watchlist-sync.js`).
The Docker build context is `web/` only, so the self-hosted account server keeps
its own copy. `tests/selfhost-account-sync.test.cjs` fails if they drift; copy the
originals over these files after changing the hosted merge rules.
