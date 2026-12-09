package android.app;

/**
 * Compile-time declarations only. At runtime Android supplies TaskStackListener,
 * including the real ITaskStackListener.Stub and transaction dispatch.
 * Do not package this class into an APK.
 */
public abstract class TaskStackListener {
    public TaskStackListener() {}
    public void onTaskStackChanged() {}
    public void onTaskFocusChanged(int taskId, boolean focused) {}
    public void onTaskMovedToFront(int taskId) {}
    public void onTaskRemoved(int taskId) {}
    public void onTaskDisplayChanged(int taskId, int displayId) {}
}
