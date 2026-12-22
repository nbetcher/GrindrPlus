# Setting up the Grindr server

The manager app downloads Grindr from the GrindrPlus server, `https://grindrplus.v6.rocks/`, instead of a
third-party site. This page covers the parts you set up once.

How it fits together:

- **The server is public and read-only for phones.** Anyone can download from it; no password.
- **GitHub uploads to it.** Only the publishing run on GitHub can put files there, with a deploy key.
- **The version list is signed.** GitHub signs `grindr/index.json` with a key only it holds. The manager has the
  matching public key built in and shows nothing that isn't signed by it. So even someone who took over the server
  couldn't add or change a version. (They could put an older signed list back; that would offer older versions again.)
- A new version only reaches the phone after you merge its pull request on GitHub.

On the server, everything is in `grindr/`:

- `index.json`: the list of versions the phone reads.
- `index.sig.json`: GitHub's signature for that list.
- `grindr-<code>-r<revision>.zip`: one download per version and table revision. These are never replaced.

**Do things in this order:**

1. Make the index-signing key (below) and commit its public half.
2. Set up the two GitHub environments and their secrets.
3. Build the manager again, so it has the public key, and install it.
4. Publish by hand once with `all` and "First publish" ticked (see "Publishing by hand"), so every approved version
   that works is on the server.

Commands run in **Git Bash** on your PC, from the GrindrPlus folder.

## 1. Make the index-signing key

**This is already done for this repository.** Do it again only if the key is lost or someone else may have it: every
phone then needs a manager built with the new public key.

This key signs the version list. The private half goes only into a GitHub secret (and a safe copy on your PC); the
public half goes into the code.

```bash
key="$HOME/.grindrplus/index-signing-key.pem"; pub=tools/release/index-signing.pub.pem
if [ -e "$key" ] || grep -q "BEGIN PUBLIC KEY" "$pub" 2>/dev/null; then
  echo "There is a key already. Nothing was changed."
else
  mkdir -p "$HOME/.grindrplus" && openssl genpkey -algorithm ed25519 -out "$key" &&
    openssl pkey -in "$key" -pubout -out "$pub"
fi
```

The command never replaces a key. To make a new one on purpose, first move both files somewhere safe. After that,
also change the key's id in the test `IndexSignatureTest`.

Then:

- Open `$HOME/.grindrplus/index-signing-key.pem` in a text editor, copy all of it (including the `-----BEGIN` and
  `-----END` lines) and paste it into the `INDEX_SIGNING_KEY` secret (next step).
- Commit **only** `tools/release/index-signing.pub.pem`. Never put the private file in the repo.
- Keep `$HOME/.grindrplus/index-signing-key.pem` safe, outside the repo (a password manager or an offline copy is
  good). If it is lost, you make a new key and every phone needs a manager built with the new public key.

Until the real public key is committed, publishing stops with "The index-signing public key hasn't been added yet",
and the manager refuses every version list.

## 2. Settings on GitHub

On GitHub: the repository → Settings → **Environments**. Make two environments:

| Environment     | Secret             | What it is                                       |
|-----------------|--------------------|--------------------------------------------------|
| `index-signing` | `INDEX_SIGNING_KEY` | the private key from step 1 (the whole PEM text) |
| `production`    | `DEPLOY_SSH_KEY`    | the private SSH key that may upload to the server |

For **both** environments, under "Deployment branches and tags", choose **Selected branches and tags** and add only
`master`. Put each secret in its environment only, not under the repository's own secrets.

No run ever holds both secrets: one job signs, another job uploads, and the job that downloads Grindr holds neither.

**The deploy key.** Make it on your PC and give the server owner only the public half:

```bash
ssh-keygen -t ed25519 -N "" -C "grindrplus-deploy" -f "$HOME/.grindrplus/deploy_key"
```

Send `$HOME/.grindrplus/deploy_key.pub` to the server owner. Paste the whole of `$HOME/.grindrplus/deploy_key` into
the `DEPLOY_SSH_KEY` secret. Keep `$HOME/.grindrplus/deploy_key` if you want to publish from your PC too (see
"Publishing from your PC"); otherwise delete both files.

**Repository settings the workflows need** (Settings → Actions → General):
- "Workflow permissions": the workflows ask for what they need themselves; leave the default.
- Tick **"Allow GitHub Actions to create and approve pull requests"**: the daily "Look for a new Grindr version"
  run opens a pull request for each new version.
- If `master` gets branch protection: the news run pushes `news.json` straight to `master`, so allow GitHub Actions
  to push there (or it fails).

**Optional secrets** (Settings → Secrets and variables → Actions → Repository secrets):

| Secret                      | Used by          | What it is                                                     |
|-----------------------------|------------------|----------------------------------------------------------------|
| `RELEASE_KEYSTORE_BASE64`   | "Build the app"  | your release keystore (`.jks`) as base64                       |
| `RELEASE_KEYSTORE_PASSWORD` | "Build the app"  | its password                                                   |
| `RELEASE_KEY_ALIAS`         | "Build the app"  | the key's alias (`key0` unless you chose another)              |
| `RELEASE_KEY_PASSWORD`      | "Build the app"  | the key's password (the keystore password if they're the same) |
| `TELEGRAM_BOT_TOKEN`        | news, "Build the app" | a Telegram bot in your news channel; without it the news run does nothing |
| `TELEGRAM_CHAT_ID`          | "Build the app"  | where "Send to Telegram" posts the APKs                        |

Use the same release key as on your PC, or phones can't update from one build to the other. "Build the app" checks
this: the key's public fingerprint is in `build_apk.yml`.

**Optional variable** (Settings → Secrets and variables → Actions → Variables):

| Variable                   | Used by | What it is                                                                          |
|----------------------------|---------|-------------------------------------------------------------------------------------|
| `TELEGRAM_NEWS_CHANNEL_ID` | news    | the number of your news channel, for example `-1001234567890`; posts from any other channel are ignored. Without it no news is fetched |

## 3. Build the manager with the public key

The manager reads the public key from `tools/release/index-signing.pub.pem` when it is built. After committing the
real key, build the manager again and install that build. A manager built before that refuses every version list.

## 4. Settings in the manager app

On the phone, open the manager → Settings → **Grindr server**. There is one setting, the **address**, already filled
in with `https://grindrplus.v6.rocks/grindr/`. Leave it unless you are told otherwise.

## Publishing by hand

On GitHub: Actions → **Publish approved Grindr tables** → Run workflow (on `master`), and type:

- a version code (the table file name without `.json`, for example `149389`) to publish one version, or
- `all` to publish every approved version. Do this once after setting up, and whenever a run was missed.

Two boxes, both normally left empty:

- **First publish**: only for a new, empty server. Without it, a run stops when the server has no version list, so a
  server hiccup can't wipe the list.
- **Also publish versions that can't start with the mod**: Grindr 26.28.0 (201109) and newer close right after opening
  once they are patched (see `docs/grindr-26.28.0-pairip.md`). Don't offer them to phones.

Publishing a version that is already up to date changes nothing. These versions are skipped, and the others are still
published:

- a version that can't start with the mod;
- a version whose table isn't finished;
- a version APKPure doesn't offer (publish it from your PC, see below);
- with `all`: a version that is already live with the same table revision.

The run's page on GitHub lists every skipped version, so look there even when the run is green. If making a version
goes wrong in any other way, the run fails, names that version and publishes nothing.

If a run fails, "Re-run failed jobs" works for a day. If it says another version was published in the meantime, start
a new run instead.

## Publishing from your PC

The publish workflow downloads Grindr from APKPure, which doesn't offer every version. Such a version is skipped by the workflow with a note, and you publish it
from your PC with `tools/publish-local.ps1` and a bundle file you have (for example from APKMirror). It does what
the workflow does, with the same checks, and Grindr's files never pass through GitHub:

0. checks that the name table is the approved one: the same as on `master` at GitHub;
1. makes the download from your bundle: every APK must be signed only with Grindr's own certificate and be the
   version its approved table is for; the APKs are copied byte for byte and the table goes in next to them;
2. reads the live version list and checks its signature with the public key in the repo;
3. adds the new version, signs the list with your private key, and checks the new signature and the zip;
4. checks that nobody published in the meantime;
5. uploads the zip and the signed list in one go over SSH, with the deploy key, to the pinned server key only.

First a dry run (no keys needed; it stops before signing):

```powershell
.\tools\publish-local.ps1 -Bundle "D:\Nearby Sharing\Grindr_26.0.1.apkm" -VersionCode 149389 -DryRun
```

Then for real, naming your two private key files (the same keys as the two secrets):

```powershell
.\tools\publish-local.ps1 -Bundle "D:\Nearby Sharing\Grindr_26.0.1.apkm" -VersionCode 149389 -SigningKey "$HOME\.grindrplus\index-signing-key.pem" -DeployKey "$HOME\.grindrplus\deploy_key"
```

The script refuses Grindr 26.28.0 (201109) and newer: they can't start with the mod.

The deploy key file must be readable only by you (Windows' own SSH refuses a key others can read).

## What happens from now on

- Every day GitHub checks for a new Grindr version. When one has no table yet, it downloads it, checks it is
  real Grindr, makes a table and opens a pull request "Support Grindr ...". Nothing is uploaded yet. Versions older
  than the newest one with a finished table are ignored.
- You look it over and merge it. Merging publishes it: GitHub downloads that version again, puts the table inside,
  signs the new version list and uploads it all at once. Then the phone can install it. (26.28.0 and newer are kept
  but not published, because they can't start with the mod.)
- If some names the mod needs to start couldn't be found, the pull request is a **draft** called "Grindr ...: needs
  names set by hand" instead. Don't merge it; see "Setting names by hand for a new version" below.
- If something fails, GitHub emails you.
- **If you merge several versions close together**, GitHub may skip one of the publishing runs (it only keeps one
  waiting at a time). To fix it, publish by hand with `all`.
- **Update GrindrPlus on your phones before you patch Grindr again after such a merge.** Merging publishes the new
  table at once, and an older GrindrPlus takes it too. If names were dropped from the table, the features of that
  older GrindrPlus that still use them stop working.
- To change a published version's table, raise the table's `"revision"`. The server never replaces a download, so
  a changed table needs a new revision (a new file name); publishing refuses a lower revision.

## For the server owner

Things that make the server safer. None of them changes how GitHub uploads.

- **HSTS:** send `Strict-Transport-Security` so phones never fall back to plain HTTP.
- **Refuse `.well-known` from CI uploads**, so an upload can never take over the HTTPS certificate check or other
  site-wide files.
- **Limit CI uploads** to the `grindr/` folder, to names ending in `.zip` or `.json`, with a size cap per file.
- **Keep a log of every accepted upload off the server**, append-only: each file's name and SHA-256. Then a change
  that didn't come from GitHub can be spotted.
- **A way to swap the deploy key:** add the new public key, Nick updates `DEPLOY_SSH_KEY` on GitHub, then remove the
  old one. Do it at once if the key may have leaked.

## Setting names by hand for a new version

Some names can't be found automatically (in `tools/scanner/catalog/keys.json` their hint starts with `pin-only`).
When a name the mod needs to start is missing, the daily check opens the pull request as a **draft** called
"Grindr 26.x.y (code): needs names set by hand". Don't merge it: the phone would not get it, because the
publishing run skips it. (GitHub won't merge a draft anyway.)

To fix it:

1. See what is missing. The top of the pull request lists the names; the report's "Not found by a recipe" list says
   why each one wasn't found. If the text has a list "Possible names, not used", those are names that only look
   alike: check them before you use them. The hint next to each name in `tools/scanner/catalog/keys.json` says how to recognise
   it.
2. On **master**, add or edit `tools/scanner/data/<code>/pins.json`, where `<code>` is the version code from the
   pull request title. One entry per name, sorted by `key` (`tools/scanner/data/201109/pins.json` is a full example):

   ```json
   {
     "pins": [
       {
         "by": "Nick",
         "key": "usersession.userSession.authTokenFlow",
         "reason": "why this is the right name",
         "value": "the name in this Grindr version"
       }
     ],
     "schema": 1
   }
   ```

   It has to be on master. Putting it only on the pull request branch doesn't work: the daily check reads it from
   master, and it leaves a pull request branch alone once someone has changed it by hand.
3. On GitHub: Actions → "Look for a new Grindr version" → Run workflow (on `master`). It makes the table again with
   your names and updates the same pull request.
4. Merge only when the pull request is no longer a draft and its title is "Support Grindr ...". If it is still a
   draft, it lists what is still missing. A name you set that fails the scanner's checks still counts as missing; the
   report's "Not found by a recipe" list says why.
