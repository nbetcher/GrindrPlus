# Setting up the Grindr server

The manager app downloads Grindr from your own server instead of a third-party site. This page sets that server up.
You do it once.

How it fits together:

- **GitHub puts files on the server** over SFTP (a file-copy connection that runs over SSH), logging in with a key.
  It can only reach one folder and can't run commands.
- **The phone downloads from the server** over HTTPS, with a user name and password.
- On the server there are two folders:
  - `staging/`: new Grindr downloads wait here until you approve them. The phone never sees this folder.
  - `published/`: approved versions, plus `index.json` (the list the phone reads). Only this folder is on the web.

A new version only reaches the phone after you merge its pull request on GitHub.

**Do things in this order:**

1. Set up the server (steps 1 to 5 below).
2. Add the secrets and settings on GitHub (step 6).
3. Do the first manual test from the PC (step 7). It puts Grindr 26.0.1 (149389) on the server: parked first, then
   published.
4. Only then merge this work into `master`. Merging starts the publishing on GitHub, and it expects 26.0.1 to be on
   the server already. If it isn't, GitHub tries to download 26.0.1 itself, which may no longer be offered, and the
   run fails.
   The same push also starts the older "Android CI" check (`.github/workflows/android.yml`, not part of this work),
   which still uses Java 11, so GitHub will email you that it failed; that is expected, not a new problem.

You need:

- A Linux server (these steps assume Ubuntu or Debian) that you can log in to with `sudo`.
- A domain name (or subdomain) pointing at the server, for example `grindr.example.com`. Use yours wherever this
  page says `grindr.example.com`.
- Ports 22 (SSH), 80 and 443 open to the internet. Port 80 is only used to get the free HTTPS certificate.
- The normal **OpenSSH** server (the `ssh` service that Ubuntu and Debian come with). Publishing swaps files in one
  step using a feature only OpenSSH has, so other SFTP servers won't work.

Commands marked **On the server** run in an SSH session on the server. Commands marked **On the PC** run in Git Bash
on your PC.

## 1. Make the folders

**On the server:**

```bash
sudo mkdir -p /srv/grindr/files/staging /srv/grindr/files/published
```

`/srv/grindr` is the "jail" for the upload user: it can't see anything outside it. Inside the jail, its folder is
`/files`. That is the value for the `GRINDR_SFTP_ROOT` secret later.

The folder must exist before the first GitHub run. The upload tool refuses a missing folder rather than creating it,
so a typo in the secret can't quietly create a folder the website never shows.

## 2. Make the upload user

This user can only copy files over SFTP: no password login, no shell, no way out of `/srv/grindr`.

**On the server:**

```bash
sudo useradd --create-home --shell /usr/sbin/nologin grindr-ci

# The jail folder must belong to root and only root may change it (SSH insists on this).
sudo chown root:root /srv/grindr
sudo chmod 755 /srv/grindr

# The upload user owns the folders it writes to.
sudo chown -R grindr-ci:grindr-ci /srv/grindr/files
sudo chmod 755 /srv/grindr/files /srv/grindr/files/published
# Waiting downloads are not readable by anyone else on the server.
sudo chmod 700 /srv/grindr/files/staging
```

Now tell SSH to lock this user in. Open the SSH settings:

```bash
sudo nano /etc/ssh/sshd_config
```

Add this at the **very end** of the file:

```
Match User grindr-ci
    ChrootDirectory /srv/grindr
    ForceCommand internal-sftp -u 022
    AuthenticationMethods publickey
    PasswordAuthentication no
    AllowTcpForwarding no
    AllowAgentForwarding no
    X11Forwarding no
    PermitTunnel no
```

What these mean, in short: jail it in `/srv/grindr`, allow only file copying, key login only, nothing else.
`-u 022` makes uploaded files readable by the web server.

Check the settings and reload SSH (if the check prints anything, fix it before reloading):

```bash
sudo sshd -t
sudo systemctl reload ssh
```

(On some systems the service is called `sshd` instead of `ssh`.)

## 3. Make the key that GitHub logs in with

A key comes in two halves: a **private** half (a secret, goes to GitHub) and a **public** half (goes on the server).

**On the PC** (no passphrase: GitHub can't type one; press Enter if asked):

```bash
ssh-keygen -t ed25519 -N "" -C grindr-ci -f ~/grindr-ci
```

This makes two files in your home folder:

- `~/grindr-ci`: the private half. It goes into the `GRINDR_SFTP_KEY` secret. Keep it somewhere safe, never in the
  GrindrPlus folder, and never share it.
- `~/grindr-ci.pub`: the public half. It goes on the server.

Copy the one line from `~/grindr-ci.pub`, then **on the server**:

```bash
sudo mkdir -p /home/grindr-ci/.ssh
sudo nano /home/grindr-ci/.ssh/authorized_keys
```

Paste the line with `restrict ` in front of it (one line), like this, then save:

```
restrict ssh-ed25519 AAAA...your key... grindr-ci
```

```bash
sudo chown -R grindr-ci:grindr-ci /home/grindr-ci/.ssh
sudo chmod 700 /home/grindr-ci/.ssh
sudo chmod 600 /home/grindr-ci/.ssh/authorized_keys
```

Check that it works **on the PC** (it should connect and show `sftp>`; type `ls`, you should see `files`, then `bye`):

```bash
sftp -i ~/grindr-ci grindr-ci@grindr.example.com
```

## 4. Get the server's ID line (for `GRINDR_SFTP_KNOWN_HOSTS`)

GitHub only connects if the server proves it is your server. It checks this against one line that you save as a
secret.

**On the PC:**

```bash
ssh-keyscan -t ed25519 grindr.example.com 2>/dev/null | grep -v '^#' > ~/grindr-known-host.txt
cat ~/grindr-known-host.txt
```

(If SSH is not on port 22, add `-p <port>` after `ssh-keyscan`.)

It prints one line that starts with your server name, then `ssh-ed25519 AAAA...`. Make sure it really is your server
by comparing fingerprints. These two commands must print the same `SHA256:...` text:

```bash
# On the PC:
ssh-keygen -lf ~/grindr-known-host.txt
# On the server:
ssh-keygen -lf /etc/ssh/ssh_host_ed25519_key.pub
```

## 5. Put the website up (Caddy)

Caddy is a web server that gets and renews the free HTTPS certificate (Let's Encrypt) by itself.

**On the server**, install it with the steps for Ubuntu/Debian at <https://caddyserver.com/docs/install>, then
make the phone's password:

```bash
caddy hash-password
```

Type the password you want the phone to use (twice). It prints a long line starting with `$2a$`; copy it.

Open Caddy's settings:

```bash
sudo nano /etc/caddy/Caddyfile
```

Replace everything in it with this (use your domain, a user name you choose, and the `$2a$...` line you copied):

```
grindr.example.com {
    root * /srv/grindr/files/published

    # Phone login.
    basic_auth {
        phone $2a$14$...paste the line from caddy hash-password...
    }

    # A file that is still uploading ends in .tmp; never hand one out.
    @partial path *.tmp
    respond @partial 404

    # Always check for a fresh version list.
    header /index.json Cache-Control "no-cache"

    file_server
}
```

Only `published/` is on the web: `staging/` is outside the folder Caddy serves, and folder listings are off.

(If Caddy is older than 2.8 it says `basic_auth` is unknown; write `basicauth` instead, or update Caddy.)

Reload Caddy:

```bash
sudo systemctl reload caddy
```

## 6. Settings on GitHub

On GitHub, open the GrindrPlus repository.

**Secrets:** Settings → Secrets and variables → Actions → New repository secret. Add these six:

| Secret | What to put in it |
|---|---|
| `GRINDR_SFTP_HOST` | The server name, e.g. `grindr.example.com` |
| `GRINDR_SFTP_PORT` | `22` (or your SSH port) |
| `GRINDR_SFTP_USER` | `grindr-ci` |
| `GRINDR_SFTP_KEY` | Everything in `~/grindr-ci` (the private half), including the `-----BEGIN` and `-----END` lines |
| `GRINDR_SFTP_KNOWN_HOSTS` | The line in `~/grindr-known-host.txt` |
| `GRINDR_SFTP_ROOT` | `/files` |

GitHub hides secrets in logs, and the tools never print them.

**Let the automation open pull requests:** Settings → Actions → General → Workflow permissions: choose **Read and
write permissions** and tick **Allow GitHub Actions to create and approve pull requests**. Then Save. (It will open
pull requests for you to check; it never merges them.)

If `master` is protected, allow GitHub Actions to push to it: the daily check saves the newest supported version in
`version.json` on `master`.

## 7. First manual test (do this before trusting GitHub)

The upload code has not talked to a real server yet, so try it once by hand from the PC. This uses the Grindr 26.0.1
bundle already on the PC and its built-in table, so it also puts 26.0.1 on the server.

**On the PC**, in Git Bash, in the GrindrPlus folder:

1. Build the upload tool:

   ```bash
   JAVA_HOME="C:\\Program Files\\Android\\Android Studio\\jbr" PATH="${PATH//\"/}" ./gradlew --no-daemon "-Dorg.gradle.jvmargs=-Xmx4g -Dfile.encoding=UTF-8" :tools:bundler:installDist
   ```

2. Give it the server settings (same values as the GitHub secrets; these last only until you close Git Bash):

   ```bash
   export JAVA_HOME="C:\\Program Files\\Android\\Android Studio\\jbr"
   export GRINDR_SFTP_HOST=grindr.example.com
   export GRINDR_SFTP_PORT=22
   export GRINDR_SFTP_USER=grindr-ci
   export GRINDR_SFTP_KEY="$(cat ~/grindr-ci)"
   export GRINDR_SFTP_KNOWN_HOSTS="$(cat ~/grindr-known-host.txt)"
   export GRINDR_SFTP_ROOT=/files
   B=tools/bundler/build/install/bundler/bin/bundler
   ```

3. Check and repack the 26.0.1 bundle (it is saved outside the GrindrPlus folder):

   ```bash
   "$B" file --in com.grindrapp.android_26.0.1-149389_4arch_7dpi_15lang_6fdec45ac310df6a13d0957e00497841_apkmirror.com.apkm --out ~/grindr-149389.zip
   ```

   It should print `"versionCode": 149389` and `"versionName": "26.0.1"`.

4. Park it on the server:

   ```bash
   "$B" stage --zip ~/grindr-149389.zip --version-code 149389
   ```

   **On the server**, `sudo ls -l /srv/grindr/files/staging` should now show `grindr-149389.zip`.

5. Publish it with its table:

   ```bash
   "$B" publish --version-code 149389 --table app/src/main/resources/grindrplus/tables/149389.json
   ```

   **On the server**, `ls -l /srv/grindr/files/published` should show `grindr-149389.zip` and `index.json`, and
   `staging/` should be empty again.

6. Run the same publish command again. It should finish without changing anything (same table, same revision).

7. Check the website **on the PC**:

   ```bash
   curl -u phone https://grindr.example.com/index.json   # asks for the password, then shows the list with 149389
   curl -I https://grindr.example.com/index.json         # without the password: must say 401
   ```

8. Check that half-uploaded files are never handed out. **On the server**:

   ```bash
   sudo -u grindr-ci touch /srv/grindr/files/published/test.tmp
   ```

   **On the PC**: `curl -I -u phone https://grindr.example.com/test.tmp` must say 404. Then **on the server**:
   `sudo rm /srv/grindr/files/published/test.tmp`.

9. Delete `~/grindr-149389.zip` from the PC if you don't need it.

If a step fails, the tool prints one plain line saying what went wrong (it never prints the key or the server
address). Fix that and run the step again; every step is safe to repeat.

## 8. Settings in the manager app

On the phone, open the manager → Settings → **Grindr server**:

- **Address:** `https://grindr.example.com/` (the address of the `published/` folder, which is what Caddy serves)
- **User name:** the user name from the Caddy settings (`phone` in the example above)
- **Password:** the password you typed into `caddy hash-password`

Tap **Test connection**. It should say how many versions are available.

## What happens from now on

- Every day GitHub checks for a new Grindr version. When one has no table yet, it downloads it, checks it is
  real Grindr, makes a table, parks the download in `staging/`, and opens a pull request "Support Grindr ...".
- You look it over and merge it. Merging publishes it: the table goes into the download, the download moves to
  `published/`, and `index.json` lists it. Then the phone can install it.
- If some names the mod needs to start couldn't be found, the pull request is a **draft** called "Grindr ...: needs
  names set by hand" instead. Don't merge it; see "Setting names by hand for a new version" below.
- If something fails, GitHub emails you.
- **If you merge several versions close together**, GitHub may skip one of the publishing runs (it only keeps one
  waiting at a time), and a version you merged may not show up on the phone. To fix it, publish everything by hand:
  on GitHub, Actions → "Publish approved Grindr tables" → Run workflow, and type `all` as the version code. Versions
  that are already up to date are left as they are.
- To publish one version again by hand (for example after a failed run): same place, and type its version code
  instead of `all`.

## Setting names by hand for a new version

Some names can't be found automatically (in `tools/scanner/catalog/keys.json` their hint starts with `pin-only`).
When a name the mod needs to start is missing, the daily check opens the pull request as a **draft** called
"Grindr 26.x.y (code): needs names set by hand". Don't merge it: the phone would not get it, and the publishing run
would refuse it and fail. (GitHub won't merge a draft anyway.)

To fix it:

1. See what is missing. The top of the pull request lists the names; the report's "Not found by a recipe" list says
   why each one wasn't found, and the hint next to each name in `tools/scanner/catalog/keys.json` says how to
   recognise it.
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
