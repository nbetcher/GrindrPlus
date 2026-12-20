# Grindr 26.28.0 and later: the pairip wall

**Short version:** Grindr added Google Play's **pairip** (Automatic Integrity Protection) in version 26.28.0.
Grindr 26.0.1 has none of it. pairip blocks both plain sideloading and any modified/re-signed build from
launching, so GrindrPlus (and a patched Grindr in general) cannot start on 26.28.0. This is a protection Grindr
opted into on the Play Console, applied by Google at distribution time — it is not part of Grindr's own source and
is not something the name tables or hooks touch. Everything the mod does happens *after* the app is running, which
pairip prevents.

This was confirmed on a real device (Samsung, Android 17) on 2026-12-19.

## What pairip is

"pairip" is Google Play's **Automatic Integrity Protection**. A developer turns it on in the Play Console; Google
applies it to the uploaded app at distribution time. It ships as two cooperating layers, both present in Grindr
26.28.0's APK set and both absent from 26.0.1:

### Layer 1 — the license / integrity gate (`com.pairip.licensecheck`)

Injected Java code. In 26.28.0 it is present as `com.pairip.licensecheck.LicenseActivity` plus supporting client
classes, initialized at process start by a pairip-injected `Application`. At launch it calls the **Play Integrity
API** for a Google-signed verdict about the install: delivered by Google Play, to an entitled account, on a genuine
device. If the verdict is negative it sends the user to the Play Store listing and finishes the app.

Observed behaviour (stock, sideloaded 26.28.0): the launch generated a keystore key under
`integrity.api.key.alias` for `com.android.vending` (the Integrity API handshake), then the Play Store
(`com.android.vending` `MainActivityPrivate`) took focus and Grindr's own activities exited. So an unmodified
sideloaded 26.28.0 bounces to Play and does not run.

### Layer 2 — the native code VM (`libpairipcore.so`)

pairip re-encodes selected app methods out of normal DEX bytecode into a private instruction set that only runs
inside `libpairipcore.so`. The original Java methods become stubs that hand control to that VM. This hides the
logic and makes it depend on the surrounding binary being exactly as Google packaged it. In 26.28.0 the VM arrives
in the ABI splits — `libpairipcore.so` is inside `split_config.arm64_v8a.apk` (and the other ABI splits) — and
loads early in startup.

Observed behaviour (patched, re-signed 26.28.0): a native `SIGSEGV` / `SEGV_ACCERR` ("accessing after secondary
allocation") inside `libpairipcore.so` at a fixed offset, on the main thread, about a second into launch — the VM
hitting a guard region during initialization in an environment it no longer recognizes because the package was
altered. The Java signature bypass (which fixes Layer 1's signature read) does not help here; this layer does not
rely on the Java signature check.

## Why patched 26.28.0 crashes instead of bouncing

- Stock sideload: the VM (Layer 2) is content (nothing modified); only the license gate (Layer 1) fails, so the app
  redirects to Play.
- Patched / re-signed: the license gate's approach is moot because the VM (Layer 2) faults first — its integrity
  assumptions (expected memory layout, guarded pages) no longer hold once LSPatch re-signs and injects its loader.

## Relationship to the rest of this project

- The per-version **name tables and hooks** are unrelated to pairip. They only matter after Grindr is running. The
  26.28.0 name-resolution work is still validated statically against the real `Grindr_26.28.0.aspk` bundle
  (`SecondSampleTest`, the scanner's scans) and the hook logic is covered by JVM unit tests — that effort is sound,
  it simply cannot be exercised on-device while pairip blocks launch.
- The **LSPatch Android-17 fix** built this session (LSPatch `core` bumped to the "decode a jfieldID before
  dereferencing it as an ArtField" commit) is a separate, real fix: without it, even a pre-pairip Grindr (26.0.1)
  crashes at launch on Android 17 from an old LSPatch bug. It is worth keeping for the versions that do run.

## Practical state

- **Grindr 26.0.1** (no pairip) is the version GrindrPlus can run on; with the LSPatch Android-17 fix it runs on
  Android 17 devices too.
- **Grindr 26.28.0 and later** cannot launch patched while pairip is in place. Treat them as unsupported for
  on-device use until that changes upstream.
