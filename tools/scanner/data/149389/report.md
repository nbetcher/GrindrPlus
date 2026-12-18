# Scan report for Grindr 26.0.1

Version code 149389, table revision 4, scanner 0.1.0.

## Counts

- Found by recipe: 0
- Found by similarity: 0
- Set by a person: 408 (3 of them only partly checked, see Events)
- Not found: 23
- Changed: 0

## Switched off on this version

Nothing is switched off.

## Optional names not found (these never switch a feature off)

- Anti Block: `db.bundledSqlite.connectionNatives`, `db.bundledSqlite.driverNatives`, `db.bundledSqlite.libraryLoader`, `db.bundledSqlite.statementNatives`, `db.chatsFile`, `db.userFile`
- Enable unlimited: `ads.interstitialEventNoInterstitialCreated`
- Favorites and blocks import: `db.bundledSqlite.connectionNatives`, `db.bundledSqlite.driverNatives`, `db.bundledSqlite.libraryLoader`, `db.bundledSqlite.statementNatives`, `db.notesFile`, `db.notesTable`, `db.userFile`
- Feature granting: `taps.tap.isViewableField`
- Keep Alive WebSocket: `thirdParty.safeDkLifecycleManager`, `thirdParty.safeDkLifecycleManager.identifyBackground`, `thirdParty.safeDkLifecycleManager.isBackgroundFlag`, `thirdParty.safeDkLifecycleManager.setBackground`, `thirdParty.safeDkLifecycleManager.setBackground.isBackground`
- Profile command: `db.bundledSqlite.connectionNatives`, `db.bundledSqlite.driverNatives`, `db.bundledSqlite.libraryLoader`, `db.bundledSqlite.statementNatives`, `db.notesFile`, `db.notesTable`, `db.userFile`
- Profile details: `profile.barProfile.isTeleporting`
- Quick block: `db.bundledSqlite.connectionNatives`, `db.bundledSqlite.driverNatives`, `db.bundledSqlite.libraryLoader`, `db.bundledSqlite.statementNatives`, `db.userFile`
- Sort grid by distance: `cascade.profileData.distanceMeters`
- Unlimited albums: `albums.album.isValid`, `albums.albumBody.getIsViewable`, `albums.albumBrief.albumName`, `albums.albumBrief.createdAt`, `albums.albumBrief.updatedAt`
- Unlimited profiles: `cascade.cachedProfile.getIsPartialProfile`

## Not found by a recipe

- `ads.interstitialEventNoInterstitialCreated`: No recipe; a person set this name, but it failed a check: no class name contains "NoInterstitialCreated"
- `ads.interstitialEventOnInterstitialDismissed`: No recipe; set by a person
- `albums.album.isValid`: No recipe; a person set this name, but it failed a check: com.grindrapp.android.chat.domain.model.Album has no method named isValid
- `albums.albumBody.getIsViewable`: No recipe; a person set this name, but it failed a check: com.grindrapp.android.chat.data.model.messagebody.AlbumBody has no method named getIsViewable
- `albums.albumBrief.albumName`: No recipe; a person set this name, but it failed a check: com.grindrapp.android.model.albums.AlbumBrief has no field named albumName
- `albums.albumBrief.createdAt`: No recipe; a person set this name, but it failed a check: com.grindrapp.android.model.albums.AlbumBrief has no field named createdAt
- `albums.albumBrief.updatedAt`: No recipe; a person set this name, but it failed a check: com.grindrapp.android.model.albums.AlbumBrief has no field named updatedAt
- `auth.loginEmailRequest`: No recipe; set by a person
- `block.blockedProfileViewHolder`: No recipe; set by a person
- `block.blockedProfileViewHolder.nameText`: No recipe; set by a person (only partly checked)
- `browse.onProfileClickedLambda`: No recipe; set by a person
- `cascade.cachedProfile.getIsPartialProfile`: No recipe; a person set this name, but it failed a check: com.grindrapp.android.persistence.model.serverdrivencascade.ServerDrivenCascadeCachedProfile has no method named getIsPartialProfile
- `cascade.cachedProfileSimpleName`: No recipe; set by a person
- `cascade.profileData.distanceMeters`: Recipe matched 0 fields
- `db.bundledSqlite.connectionNatives`: Recipe matched 0 classes
- `db.bundledSqlite.driverNatives`: Recipe matched 0 classes
- `db.bundledSqlite.libraryLoader`: Recipe matched 0 classes
- `db.bundledSqlite.statementNatives`: Recipe matched 0 classes
- `db.chatsFile`: A person must set this name
- `db.notesFile`: A person must set this name
- `db.notesTable`: A person must set this name
- `db.userFile`: A person must set this name
- `home.bottomNavigationRouteStore`: No recipe; set by a person
- `network.webSocketClientImpl.authToken`: No recipe; set by a person
- `profile.barProfile.isTeleporting`: No recipe; a person set this name, but it failed a check: no class has a field named isTeleporting
- `profile.profileBarBinding.displayName`: No recipe; set by a person (only partly checked)
- `taps.tap.isViewableField`: No recipe
- `thirdParty.safeDkBackgroundListener.onForeground`: No recipe; set by a person (only partly checked)
- `thirdParty.safeDkLifecycleManager`: No recipe; a person set this name, but it failed a check: there is no class named com.safedk.android.internal.b
- `thirdParty.safeDkLifecycleManager.identifyBackground`: No recipe; a person set this name, but it failed a check: its class (thirdParty.safeDkLifecycleManager) was not found
- `thirdParty.safeDkLifecycleManager.isBackgroundFlag`: No recipe; a person set this name, but it failed a check: its class (thirdParty.safeDkLifecycleManager) was not found
- `thirdParty.safeDkLifecycleManager.setBackground`: No recipe; a person set this name, but it failed a check: its class (thirdParty.safeDkLifecycleManager) was not found
- `thirdParty.safeDkLifecycleManager.setBackground.isBackground`: No recipe; a person set this name, but it failed a check: its method (thirdParty.safeDkLifecycleManager.setBackground) was not found

## Helper names (used by recipes, not in the table)

- `anchor.g1.authLoginEmail`: `e` (found by recipe)
- `anchor.g1.chatInterstitialEmitter`: `mo.b1$a$a` (found by recipe)
- `anchor.g1.chatInterstitialEmitterInit`: `<init>` (found by recipe)
- `anchor.g1.chatMessage`: `com.grindrapp.android.chat.domain.model.ChatMessage` (found by recipe)
- `anchor.g1.chatMessageContent`: `com.grindrapp.android.chat.domain.model.ChatMessageContent` (found by recipe)
- `anchor.g1.chatMessageMetaData`: `com.grindrapp.android.chat.model.ChatMessageMetaData` (found by recipe)
- `anchor.g1.conversationDeleteNotificationIds`: `conversationIds` (found by recipe)
- `anchor.g1.expiringImageBody.duration`: `duration` (found by recipe)
- `anchor.g1.expiringImageBody.viewsRemaining`: `viewsRemaining` (found by recipe)
- `anchor.g1.expiringPhotoStatusResponse.available`: `available` (found by recipe)
- `anchor.g1.expiringPhotoStatusResponse.total`: `total` (found by recipe)
- `anchor.g1.expiringVideoBody.maxViews`: `maxViews` (found by recipe)
- `anchor.g1.expiringVideoBody.viewsRemaining`: `viewsRemaining` (found by recipe)
- `anchor.g1.homeRestartCollector`: `cd0.j2$a$a` (found by recipe)
- `anchor.g1.homeRestartCollectorInit`: `<init>` (found by recipe)
- `anchor.g1.homeRestartLambdaInner`: `cd0.j2$a` (found by recipe)
- `anchor.g1.homeRestartLambdaInnerInit`: `<init>` (found by recipe)
- `anchor.g1.httpExceptionResponse`: `com.grindrapp.android.network.http.HttpExceptionResponse` (found by recipe)
- `anchor.g1.profile.isBlockable`: `isBlockable` (found by recipe)
- `anchor.g1.profileViewState.isChatPaywalled`: `isChatPaywalled` (found by recipe)
- `anchor.g2.addSavedPhraseRequest`: `com.grindrapp.android.chat.data.datasource.api.model.AddSavedPhraseRequest` (found by recipe)
- `anchor.g2.alertDialogBuilder`: `androidx.appcompat.app.AlertDialog$Builder` (found by recipe)
- `anchor.g2.assignment`: `com.grindrapp.android.featureflags.model.Assignment` (found by recipe)
- `anchor.g2.blockedProfilesAdapter`: `vb0.m0` (found by recipe)
- `anchor.g2.cacheState.items`: `items` (found by recipe)
- `anchor.g2.cachedProfile.isPartialProfile`: `isPartialProfile` (found by recipe)
- `anchor.g2.cachedProfile.upsellType`: `upsellType` (found by recipe)
- `anchor.g2.chatRestService.addSavedPhrase`: `l` (found by recipe)
- `anchor.g2.chatRestService.deleteSavedPhrase`: `k` (found by recipe)
- `anchor.g2.chatRestService.incrementPhraseFrequency`: `v` (found by recipe)
- `anchor.g2.inserts.mpuFree`: `mpuFree` (found by recipe)
- `anchor.g2.inserts.mpuXtra`: `mpuXtra` (found by recipe)
- `anchor.g2.profile.profileId`: `profileId` (found by recipe)
- `anchor.g2.profileBarBinding`: `sr.ib` (found by recipe)
- `anchor.g2.profileViewBinding`: `sr.jb` (found by recipe)
- `anchor.g2.profileViewState.height`: `height` (found by recipe)
- `anchor.g2.profileViewState.shouldLockQuickbar`: `shouldLockQuickbar` (found by recipe)
- `anchor.g2.profileViewState.weight`: `weight` (found by recipe)
- `anchor.g2.profileWithPhoto.profile`: `profile` (found by recipe)
- `anchor.g2.tap.isViewable`: `isViewable` (found by recipe)
- `anchor.g2.tapsInboxEntity.isViewable`: `isViewable` (found by recipe)
- `anchor.g2.upsellsV8.mpuFree`: `mpuFree` (found by recipe)
- `anchor.g2.upsellsV8.mpuXtra`: `mpuXtra` (found by recipe)
- `anchor.g3.albumsService.getAlbum`: `g` (found by recipe)
- `anchor.g3.albumsService.getAlbumsShares`: `v` (found by recipe)
- `anchor.g3.albumsService.removeAlbumShares`: `r` (found by recipe)
- `anchor.g3.albumsService.viewAlbum`: `o` (found by recipe)
- `anchor.g3.serverNotification.notificationId`: `notificationId` (found by recipe)
- `anchor.g3.serverNotification.payload`: `payload` (found by recipe)
- `anchor.g3.serverNotification.status`: `status` (found by recipe)
- `anchor.g3.spankBankPaywallContent`: `com.grindrapp.android.albums.spankbank.domain.model.SpankBankPaywallContent` (found by recipe)
- `anchor.g3.userSession.profileIdText`: `l` (found by recipe)
- `anchor.p6.appConfiguration`: `com.grindrapp.android.platform.config.AppConfiguration` (found by recipe)

## Events

- The name a person set for block.blockedProfileViewHolder.nameText was only partly checked: no class is linked to it, so it was only checked that some class has a field named b
- The name a person set for profile.profileBarBinding.displayName was only partly checked: no class is linked to it, so it was only checked that some class has a field named c
- The name a person set for thirdParty.safeDkBackgroundListener.onForeground was only partly checked: no class is linked to it, so it was only checked that some class has a method named h
