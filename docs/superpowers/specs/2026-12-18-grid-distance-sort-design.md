# Grid distance sort: design (short)

Date: 2026-12-18. Approved by Nick ("Yes, build it") after the research in
`.superpowers/sdd/2026-12-17-grindr-version-migration/cascade-sorting.md` (local, not committed).

## Intent
The main grid (Cascade) should run in distance order. Today Grindr's server sends a couple of screens of nearby
profiles, then several pages of a "my type"-style block (thin/lean/muscular bodies) farther away, then nearby
profiles again. The order comes from the server: the app shows items exactly as sent, the request has no sort
setting, and the odd block arrives as ordinary profile items with a `distanceMeters` value.

## Goals / non-goals / anti-goals
- Goal: the grid reads in (near-)distance order on Grindr 26.0.1 and 26.28.0, as its own feature with one on/off
  switch ("Sort grid by distance", on by default — lead's call, Nick asked for it).
- Non-goals: changing what the mod sends to Grindr (no new parameters, no different endpoint); a perfect global sort
  (pages arrive one at a time; nearby profiles found later can't be moved above what you already scrolled past).
- Anti-goals: an empty or broken grid page; losing profiles (every profile the server sent is shown eventually);
  touching non-profile items (ads, headers, rows); any change when the switch is off; anything that changes 26.0.1
  for other features.

## Approach (chosen)
Considered: (1) sort each page alone — doesn't fix it, the odd block fills whole pages; (2) re-sort everything
loaded so far — puts nearby profiles above where you've scrolled; (3) **hold back far profiles across pages —
chosen.**

Rule ("release the closest N"), per grid page, in order:
- Reset all state when page 1 is loaded (new grid, filter or location change) and when the page's `shuffled` flag is
  true (then pass the page through untouched; the user asked for shuffle).
- Split the page's items into profile slots (profile items that carry a distance) and everything else. Everything
  else (including profiles without a distance) keeps its exact position.
- Candidates = profiles held back from earlier pages + this page's profiles. Release the N closest candidates
  (N = this page's profile-slot count, so page sizes don't change), in ascending distance, stable for ties (keep
  server order); hold back the rest.
- On the last page (`nextPage` empty/null), after the page's own N, append every held-back profile in distance order.
- Cap the held-back pool (e.g. 500); past the cap, release the farthest-held first, so nothing is lost.
- If anything about a page's shape is unexpected (no items list, items without the expected distance field, types
  that can't be read), pass the page through untouched and log one plain line; the grid then simply shows the
  server's order.
- The algorithm is a plain Kotlin class with no Xposed/Android types, fully unit-tested.

## Where it hooks (left to the builder, with rules)
The hook must see each server page exactly once, in page order, before the grid shows or saves it, on both versions.
Candidates: the parsed `CascadeResponse` (constructor or the place the v4/cascade answer is turned into it), or the
v4/cascade service call's result via the mod's Retrofit service hooks. The mod's okhttp-level `AssignmentsInterceptor`
JSON rewrite is not usable on 26.28.0 (Grindr stripped its okhttp methods) and should not be the only path. New
Grindr names go into the name table as keys with recipes that resolve on both 26.0.1 and 26.28.0 (same rules as the
26.28.0 round: stable anchors, unsure means unresolved, 26.0.1 values exact). If one version can't be hooked safely,
that version's keys stay unresolved and the feature is off there (gated by its keys).

## Constraints
26.0.1 behaviour of every other feature unchanged; tests written during work, run at the end; Grindr names only via
the name table; no Grindr code or text in the repo beyond class/member names; plain wording; no AI attribution.

## Effort
About a day of building. Not verified on a phone until Nick installs it.
