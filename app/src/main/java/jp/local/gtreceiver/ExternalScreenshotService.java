package jp.local.gtreceiver;
import android.accessibilityservice.AccessibilityService;
import android.view.accessibility.AccessibilityEvent;

public class ExternalScreenshotService extends AccessibilityService {
    static volatile ExternalScreenshotService active;
    @Override protected void onServiceConnected(){ super.onServiceConnected(); active=this; }
    @Override public void onAccessibilityEvent(AccessibilityEvent event) { /* no event data collected */ }
    @Override public void onInterrupt() {}
    @Override public boolean onUnbind(android.content.Intent intent){ if(active==this)active=null; return super.onUnbind(intent); }
    @Override public void onDestroy(){ if(active==this)active=null; super.onDestroy(); }
}
