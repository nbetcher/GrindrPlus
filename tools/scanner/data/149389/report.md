# Scan report for Grindr 26.0.1

Version code 149389, table revision 5, scanner 0.1.0.

## Counts

- Found by recipe: 0
- Found by similarity: 0
- Set by a person: 428 (3 of them only partly checked, see Events)
- Not found: 60
- Changed: 0

## Switched off on this version

Nothing is switched off.

## Not needed here (another name stands in)

- Chat terminal: `chat.outgoingMessage.content` (`chat.messageMetaData.chatMessage` stands in), `chat.outgoingMessage.recipientId` (`chat.messageContent.recipient` stands in), `chat.outgoingMessage.senderId` (`chat.messageContent.sender` stands in), `chat.outgoingMessageBody.text` (`chat.messageContent.body` stands in), `chat.outgoingMessageContent.body` (`chat.chatMessage.content` stands in), `chat.outgoingMessageSender` (`chat.messageHandler` stands in), `chat.outgoingMessageSender.send` (`chat.messageHandler.sendMessage` stands in), `chat.outgoingMessageSender.send.message` (`chat.messageHandler.sendMessage.metaData` stands in)
- Expiring media: `chat.expiringImageBubbleMapper` (`chat.expiringImageBodyUiData` stands in), `chat.expiringImageBubbleMapper.map` (`chat.expiringImageBodyUiData.hasViewsRemaining` stands in), `chat.expiringVideoBubbleMapper` (`chat.expiringVideoBody.getMaxViews` stands in), `chat.expiringVideoBubbleMapper.map` (`chat.expiringVideoBody.getViewsRemaining` stands in), `chat.messageBody.viewsRemaining` (`chat.expiringImageBody.getViewsRemaining` stands in), `chat.messageWithBody.body` (`chat.expiringVideoBody.url` stands in), `chat.videoPlaybackMetadata` (`chat.expiringVideoBody` stands in), `ctor.expiringImageMetadata.signedUrl` (`chat.expiringImageBody.getUrl` stands in), `ctor.expiringImageMetadata.viewingDuration` (`chat.expiringImageBody.getDuration` stands in), `ctor.videoPlaybackMetadata.mediaId` (`chat.expiringVideoBody.mediaId` stands in), `ctor.videoPlaybackMetadata.signedUrl` (`chat.expiringVideoBody.getUrl` stands in)
- Notification Alerts: `notifications.rePromptCheck` (`notifications.reminderManager` stands in), `notifications.rePromptCheck.shouldAsk` (`notifications.reminderManager.showWarning` stands in)
- Online indicator: `presence.onlineUntilCheck` (`presence.onlineIndicatorUtils` stands in), `presence.onlineUntilCheck.isOnline` (`presence.onlineIndicatorUtils.shouldShowOnlineIndicator` stands in), `presence.onlineUntilCheck.isOnline.onlineUntil` (`presence.onlineIndicatorUtils.shouldShowOnlineIndicator.lastSeen` stands in)

## Optional names not found (these never switch a feature off)

- Anti Block: `db.bundledSqlite.connectionNatives`, `db.bundledSqlite.driverNatives`, `db.bundledSqlite.libraryLoader`, `db.bundledSqlite.statementNatives`, `db.chatsFile`, `db.userFile`
- Disable boosting: `boost.onDemandRowsState`, `boost.onDemandRowsState.boost`, `boost.onDemandRowsState.rightNow`, `boost.onDemandRowsState.roam`, `boost.rightNowMicrosFabUiModel.isBoostFabClickEnabled`
- Enable unlimited: `ads.interstitialEventNoInterstitialCreated`
- Expiring media: `chat.expiringImageBubbleMapper.map.message`, `chat.expiringImageMetadata`, `chat.expiringVideoBubbleMapper.map.message`, `chat.messageBody.mediaId`, `chat.messageBody.messageId`, `chat.messageBody.url`
- Favorites and blocks import: `db.bundledSqlite.connectionNatives`, `db.bundledSqlite.driverNatives`, `db.bundledSqlite.libraryLoader`, `db.bundledSqlite.statementNatives`, `db.notesFile`, `db.notesTable`, `db.userFile`
- Feature granting: `taps.tap.isViewableField`
- Keep Alive WebSocket: `thirdParty.safeDkLifecycleManager`, `thirdParty.safeDkLifecycleManager.identifyBackground`, `thirdParty.safeDkLifecycleManager.isBackgroundFlag`, `thirdParty.safeDkLifecycleManager.setBackground`, `thirdParty.safeDkLifecycleManager.setBackground.isBackground`
- Notification Alerts: `notifications.permissionPrefs`
- Online indicator: `presence.onlineUntilCheck.isOnline.profileId`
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
- `boost.onDemandRowsState`: Recipe matched 0 classes
- `boost.onDemandRowsState.boost`: Recipe needs boost.onDemandRowsState, which was not found
- `boost.onDemandRowsState.rightNow`: Recipe needs boost.onDemandRowsState, which was not found
- `boost.onDemandRowsState.roam`: Recipe needs boost.onDemandRowsState, which was not found
- `boost.rightNowMicrosFabUiModel.isBoostFabClickEnabled`: Recipe matched 0 fields
- `browse.onProfileClickedLambda`: No recipe; set by a person
- `cascade.cachedProfile.getIsPartialProfile`: No recipe; a person set this name, but it failed a check: com.grindrapp.android.persistence.model.serverdrivencascade.ServerDrivenCascadeCachedProfile has no method named getIsPartialProfile
- `cascade.cachedProfileSimpleName`: No recipe; set by a person
- `cascade.profileData.distanceMeters`: Recipe matched 0 fields
- `chat.expiringImageBubbleMapper`: Recipe needs anchor.em.expiringImageBubbleInit, which was not found
- `chat.expiringImageBubbleMapper.map`: Recipe needs chat.expiringImageBubbleMapper, which was not found
- `chat.expiringImageBubbleMapper.map.message`: Recipe needs anchor.em.messageWithBody, which was not found
- `chat.expiringImageMetadata`: Recipe matched 0 classes
- `chat.expiringVideoBubbleMapper`: Recipe needs anchor.em.expiringVideoBubbleInit, which was not found
- `chat.expiringVideoBubbleMapper.map`: Recipe needs chat.expiringVideoBubbleMapper, which was not found
- `chat.expiringVideoBubbleMapper.map.message`: Recipe needs anchor.em.messageWithBody, which was not found
- `chat.messageBody.mediaId`: Recipe needs anchor.em.messageBody, which was not found
- `chat.messageBody.messageId`: Recipe needs anchor.em.messageBody, which was not found
- `chat.messageBody.url`: Recipe needs anchor.em.messageBody, which was not found
- `chat.messageBody.viewsRemaining`: Recipe needs anchor.em.messageBody, which was not found
- `chat.messageWithBody.body`: Recipe needs anchor.em.messageBody, which was not found
- `chat.outgoingMessage.content`: Recipe needs anchor.ct.outgoingMessage, which was not found
- `chat.outgoingMessage.recipientId`: Recipe needs anchor.ct.outgoingMessage, which was not found
- `chat.outgoingMessage.senderId`: Recipe needs anchor.ct.outgoingMessage, which was not found
- `chat.outgoingMessageBody.text`: Recipe needs anchor.ct.outgoingMessageBody, which was not found
- `chat.outgoingMessageContent.body`: Recipe needs anchor.ct.outgoingMessageBody, which was not found
- `chat.outgoingMessageSender`: Recipe needs anchor.ct.entityWrapperInputInit, which was not found
- `chat.outgoingMessageSender.send`: Recipe needs chat.outgoingMessageSender, which was not found
- `chat.outgoingMessageSender.send.message`: Recipe needs anchor.ct.outgoingMessage, which was not found
- `chat.videoPlaybackMetadata`: Recipe matched 0 classes
- `ctor.expiringImageMetadata.signedUrl`: Recipe needs chat.expiringImageMetadata, which was not found
- `ctor.expiringImageMetadata.viewingDuration`: Recipe needs chat.expiringImageMetadata, which was not found
- `ctor.videoPlaybackMetadata.mediaId`: Recipe needs chat.videoPlaybackMetadata, which was not found
- `ctor.videoPlaybackMetadata.signedUrl`: Recipe needs chat.videoPlaybackMetadata, which was not found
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
- `notifications.permissionPrefs`: Recipe matched 0 classes
- `notifications.rePromptCheck`: Recipe needs notifications.permissionPrefs, which was not found
- `notifications.rePromptCheck.shouldAsk`: Recipe needs notifications.rePromptCheck, which was not found
- `presence.onlineUntilCheck`: Recipe matched 0 classes
- `presence.onlineUntilCheck.isOnline`: Recipe needs presence.onlineUntilCheck, which was not found
- `presence.onlineUntilCheck.isOnline.onlineUntil`: Recipe needs presence.onlineUntilCheck.isOnline, which was not found
- `presence.onlineUntilCheck.isOnline.profileId`: Recipe needs presence.onlineUntilCheck.isOnline, which was not found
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

- `anchor.ct.entityWrapperInput`: Recipe needs anchor.ct.outgoingMessage, which was not found
- `anchor.ct.entityWrapperInputInit`: Recipe needs anchor.ct.entityWrapperInput, which was not found
- `anchor.ct.outgoingMessage`: Recipe matched 0 classes
- `anchor.ct.outgoingMessageBody`: Recipe matched 0 classes
- `anchor.ct.outgoingMessageContent`: Recipe matched 0 classes
- `anchor.em.expiringImageBubble`: `com.grindrapp.android.chat.ui.model.chatmessage.body.ChatMessageBodyUiModel$ExpiringImage` (found by recipe)
- `anchor.em.expiringImageBubbleInit`: Recipe matched 2 methods
- `anchor.em.expiringVideoBubble`: `com.grindrapp.android.chat.ui.model.chatmessage.body.ChatMessageBodyUiModel$Video` (found by recipe)
- `anchor.em.expiringVideoBubbleInit`: Recipe matched 2 methods
- `anchor.em.getSingleMessage`: `h` (found by recipe)
- `anchor.em.messageBody`: Recipe matched 0 classes
- `anchor.em.messageWithBody`: Recipe matched 0 classes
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
- `anchor.ok.realChain`: `okhttp3.internal.http.RealInterceptorChain` (found by recipe)
- `anchor.ok.realChainInit`: `<init>` (found by recipe)
- `anchor.p6.appConfiguration`: `com.grindrapp.android.platform.config.AppConfiguration` (found by recipe)

## Events

- The name a person set for block.blockedProfileViewHolder.nameText was only partly checked: no class is linked to it, so it was only checked that some class has a field named b
- The name a person set for profile.profileBarBinding.displayName was only partly checked: no class is linked to it, so it was only checked that some class has a field named c
- The name a person set for thirdParty.safeDkBackgroundListener.onForeground was only partly checked: no class is linked to it, so it was only checked that some class has a method named h
