package com.grindrplus.bridge;

import com.grindrplus.bridge.IModuleCallback;

interface IBridgeService {
    String getConfig();
    void setConfig(String config);
    void log(String level, String source, String message, String hookName);
    void writeRawLog(String content);
    void clearLogs();
    boolean shouldRegenAndroidId(String packageName);
    String getForcedLocation(String packageName);
    void deleteForcedLocation(String packageName);
    void logBlockEvent(String profileId, String displayName, boolean isBlock, String packageName);
    String getBlockEvents();
    boolean isLSPosed();
    void clearBlockEvents();
    void logTaskRun(String taskId, boolean success, String error, long durationMs);
    String getTaskRuns();
    void clearTaskRuns();
    void sendNotification(String title, String message, int notificationId, String channelId, String channelName, String channelDescription);
    void sendNotificationWithActions(String title, String message, int notificationId, String channelId,
                                    String channelName, String channelDescription,
                                    in String[] actionLabels, in String[] actionIntents, in String[] actionData);
    void registerModuleCallback(String packageName, IModuleCallback callback);
    // Only the manager itself calls this. True when a running Grindr got the request.
    boolean requestTaskRun(String packageName, String taskId);

    // Added at the end so modules built before them (embedded in an older patched Grindr)
    // keep calling the methods above with the same transaction numbers.

    // Applies a settings patch (com.grindrplus.core.ConfigPatch format) to the current file.
    void applyConfigPatch(String patchJson);
    // Same as logBlockEvent / logTaskRun, with the time the event happened.
    void logBlockEventAt(String profileId, String displayName, boolean isBlock, String packageName, long occurredAt);
    void logTaskRunAt(String taskId, boolean success, String error, long durationMs, long occurredAt);

    // Which calls this manager knows. A manager from before this call answers 0: Android ignores a call
    // the other side doesn't know, without an error. Every later addition raises the number, and the
    // module checks it before using the new call.
    int getBridgeVersion();
}
