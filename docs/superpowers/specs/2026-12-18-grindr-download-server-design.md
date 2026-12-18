# Grindr download server (grindrplus.v6.rocks): design (short)

Date: 2026-12-18. Replaces the SFTP + staging + basic-auth server part of
`2026-12-17-grindr-version-migration-design.md` (sections 4, 5 and the manager's server settings). Nick's decisions:
the server is **public** (no password); **CI signs** the download index.

## The server (facts from its owner)
- `https://grindrplus.v6.rocks/`, static files only (Caddy), GET/HEAD, no directory listings, HTTPS (Let's Encrypt).
- `.json` (and .txt/.xml/.yaml/.html/no extension): `no-cache` + ETag — a replaced `index.json` is seen at once.
  Everything else (`.zip`, `.sig`, `.apk`): cached up to ~8 days → **never replace a non-JSON file under the same
  name**; every bundle gets a unique name.
- Upload: one tar stream over SSH to `deploy@grindrplus.v6.rocks`; everything in one upload goes live atomically;
  same path = replaced; nothing is ever deleted. Rejected: non-tar, empty, >2 GiB, >10,000 files, non-regular files,
  absolute paths, `..`, control characters, any path part starting with `.`, low disk, >30 min.
- Host key (pin; `StrictHostKeyChecking=yes`, never disable):
  `grindrplus.v6.rocks ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIHmnVbAoxf7CHF7EcNG6i32cZNVNmQ3ZJ1iyX6rYzPJQ`.

## Layout on the server
- `grindr/index.json` — schema 2: `{ "schema": 2, "versions": [ { "versionName", "versionCode", "tableRevision",
  "file", "size", "sha256" } ] }`, sorted by versionCode, canonical JSON. Replaced on each publish.
- `grindr/index.sig.json` — `{ "schema": 1, "keyId": "<id>", "signature": "<base64>" }`, a raw Ed25519 signature
  over the exact bytes of `index.json`. It is a `.json` name on purpose: `.json` is never cached, so the signature
  is never served stale next to a fresh index (a `.sig` name would be cached for days).
- `grindr/grindr-<versionCode>-r<tableRevision>.zip` — the bundle zip (APKs + `bundle-note.json` +
  `name-table.json`), never replaced; a corrected table means a new revision and a new file name.

## Who holds what
- GitHub environment `index-signing` (limited to `master`): secret `INDEX_SIGNING_KEY` (Ed25519 private key, PEM).
- GitHub environment `production` (limited to `master`): secret `DEPLOY_SSH_KEY`.
- No job holds both. The job that runs apkeep (third-party binary) holds neither.
- The Ed25519 **public** key is committed (`tools/release/index-signing.pub.pem`) and built into the manager.

## Publish flow (on merge of a table change to `master`, and by hand)
1. Job "prepare" (no secrets): for each new/changed table: fetch Grindr with apkeep, run the bundler's checks
   (Grindr signature, version, processor part), refuse a table whose core names aren't all resolved, repack and put
   the table inside → `grindr-<code>-r<rev>.zip`; output its name, size and SHA-256; keep the zip for the upload job
   in an Actions cache keyed by the run (never a workflow artifact, never committed).
2. Job "sign" (`index-signing`): fetch the current `grindr/index.json` + `index.sig.json` from the server and verify
   them with the committed public key (missing on the very first publish is allowed; a bad signature stops the run);
   add/replace the entries from step 1 (refuse a lower tableRevision for a version already listed, and refuse a file
   name already listed with a different SHA-256); write canonical `index.json`; sign it; pass both small files on
   (a short-lived artifact is fine: they contain no Grindr files).
3. Job "upload" (`production`): restore the zips; check each one's size and SHA-256 against the signed index;
   verify the signature again; tar exactly `grindr/<zips>` + `grindr/index.json` + `grindr/index.sig.json` in ONE
   upload with the reference ssh command; deploy key written only in that step and removed in an always() step.
- The daily scan workflow no longer uploads anything (there's no private place on the server); it only opens the PR.

## Manager
- Server settings: one field, the address, prefilled `https://grindrplus.v6.rocks/grindr/`; no user name/password.
- Reads `index.json` + `index.sig.json`; verifies the Ed25519 signature with the built-in public key before showing
  any version (plain refusal message otherwise); then downloads `<file>` and checks size + SHA-256 against the
  signed entry, then every existing check (Grindr signature on every APK, table/note/base version codes, table
  schema). A taken-over server can then neither add nor change an entry (every forgery fails the signature or a
  content check).
- **Known gap, not yet fixed (2026-12-18, Nick deferred):** the signed index carries no monotonic generation and
  the manager keeps no "highest seen" state, so a taken-over server or a stolen deploy key can **replay an older,
  still-validly-signed index** to downgrade or freeze the phone on an older genuine Grindr / lower table revision.
  This is a downgrade/freeze, not malware injection (the replayed bundle is still genuine Grindr-signed). To close
  it: sign a monotonic generation into the index, have the manager refuse an older one, and have CI carry the
  generation forward independently of the server-served base. Until then, do not rely on the server for rollback
  protection.

## Not changing
Grindr-signature checks, the table baking, the schema-2 rule, the scan PR flow, 26.0.1 behaviour of the mod.

## Server-side recommendations (for the server conversation)
HSTS; refuse `.well-known` from CI uploads; limit CI uploads to `grindr/` with `.zip`/`.json` names and a per-file
size cap; an off-server, append-only log of accepted uploads (names + SHA-256); a rotation path for the deploy key.
