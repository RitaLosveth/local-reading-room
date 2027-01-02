package com.rita.pdftool;

import android.app.Activity;
import android.app.KeyguardManager;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
// api-guard: 29 — these types are used only by modernPrompt, below the SDK check.
import android.hardware.biometrics.BiometricManager.Authenticators;
import android.hardware.biometrics.BiometricPrompt;
import android.os.Build;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.Window;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Set;
import java.util.WeakHashMap;

/** Gate content creation, resume and intent delivery, including the standalone video player. */
abstract class ProtectedActivity extends Activity {
    private static final int CREDENTIAL = 61412;
    private final Set<Dialog> dialogs = Collections.newSetFromMap(new WeakHashMap<>());
    private Bundle saved;
    private boolean created, covered, resumed, replacing;
    private PrivacyScope rendered;
    private Intent incoming;
    private Runnable pendingResult;
    private Runnable approved, cancelled;
    private CancellationSignal signal;

    protected void prepareWindow() { }
    protected abstract void createContent(Bundle state);
    protected abstract void resumeContent();
    protected abstract void contentResult(int request, int result, Intent data);
    protected boolean privateContent() { return false; }
    protected void switchContent(Intent intent) { }
    final boolean hasContent() { return created && !replacing; }
    final boolean contentReady() { return hasContent() && !covered; }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        Prefs.init(this);
        prepareWindow();
        Protection.init(this);
        Protection.expire();
        saved = state;
        if (needsUnlock()) cover(true);
        else createOnce();
    }

    private void createOnce() {
        if (created) return;
        created = true;
        rendered = PrivacyScope.current;
        createContent(saved);
        saved = null;
    }

    @Override protected void onStart() {
        super.onStart();
        Protection.expire();
        Protection.session.start();
        if (needsUnlock() || staleLibrary()) cover(true);
    }

    private boolean needsFolders() {
        if (!PrivacyScope.current.locked) return false;
        // Returning from a file picker can cross the timeout. Keep a pending export or
        // relink alive only after re-verifying the scope in which it was requested.
        if (this instanceof MainActivity)
            return pendingResult != null && rendered != null && rendered.unlocked;
        Intent launch = incoming != null ? incoming : getIntent();
        return privateContent()
                || PrivacyScope.hidden(Util.canonicalPath(launch.getStringExtra("path")))
                || PrivacyScope.hidden(Util.canonicalPath(launch.getStringExtra("local_path")))
                || LocalDocuments.hidden(launch.getData())
                || saved != null && (PrivacyScope.hidden(saved.getString("novel_path"))
                    || PrivacyScope.hidden(saved.getString("state_path")));
    }

    private boolean needsUnlock() { return Protection.locked() || needsFolders(); }

    private boolean staleLibrary() {
        return this instanceof MainActivity && created && rendered != PrivacyScope.current;
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        enter();
    }

    private void enter() {
        if (!resumed || replacing || isFinishing() || isDestroyed()) return;
        if (needsUnlock()) {
            cover(true);
            if (approved == null) verify(needsFolders() ? "验证后打开隐私文件" : "解锁本地阅览室", () -> {
                Protection.session.appVerified = true;
                if (needsFolders()) Protection.unlockFolders();
                enter();
            }, this::finish);
            return;
        }
        // A cached workspace can own open dialogs, search indexes and recycled rows from another scope.
        if (staleLibrary() && pendingResult != null && rendered.unlocked && PrivacyScope.current.unlocked
                && rendered.roots.equals(PrivacyScope.current.roots)) rendered = PrivacyScope.current;
        if (staleLibrary()) {
            replacing = true;
            cover(true);
            recreate();
            return;
        }
        cover(false);
        if (incoming != null) {
            Intent next = incoming;
            incoming = null;
            if (created) switchContent(next);
            else { setIntent(next); saved = null; }
        }
        createOnce();
        if (isFinishing()) return;
        if (pendingResult != null) {
            Runnable result = pendingResult;
            pendingResult = null;
            result.run();
        }
        resumeContent();
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (intent == null || !(this instanceof NovelActivity)) return;
        incoming = intent;
        if (needsUnlock()) cover(true);
        if (resumed) enter();
    }

    @Override protected void onPause() {
        resumed = false;
        super.onPause();
    }

    @Override protected void onStop() {
        if (Protection.sensitive()) cover(true);
        // Android 11+ presents a system window. Drop an abandoned request when another
        // activity covers this screen so it cannot sit above the next document.
        if (Build.VERSION.SDK_INT >= 30 && signal != null) {
            CancellationSignal active = signal;
            signal = null;
            active.cancel();
            complete(false);
        }
        if (Protection.session.stop(SystemClock.elapsedRealtime(), isChangingConfigurations())
                && Protection.sensitive()) Protection.stopMedia(this);
        super.onStop();
    }

    @Override protected void onDestroy() {
        approved = cancelled = pendingResult = null;
        if (signal != null) signal.cancel();
        // Scope changes recreate the workspace even if a library or statistics dialog was open.
        // A covered dialog is invisible but its window can still be attached.
        for (Dialog dialog : new ArrayList<>(dialogs)) dialog.dismiss();
        dialogs.clear();
        super.onDestroy();
    }

    private void cover(boolean hide) {
        if (covered == hide) return;
        covered = hide;
        View content = findViewById(android.R.id.content);
        if (content != null) content.setVisibility(hide ? View.INVISIBLE : View.VISIBLE);
        updateProtection();
    }

    final void updateProtection() {
        Protection.apply(this, covered);
        for (Dialog dialog : dialogs) protect(dialog.getWindow());
    }

    private void protect(Window window) {
        if (window == null) return;
        Protection.secure(window, covered);
        window.getDecorView().setVisibility(covered ? View.INVISIBLE : View.VISIBLE);
    }

    static void protectDialog(Context owner, Dialog dialog) {
        while (!(owner instanceof Activity) && owner instanceof android.content.ContextWrapper)
            owner = ((android.content.ContextWrapper)owner).getBaseContext();
        if (!(owner instanceof ProtectedActivity)) return;
        ProtectedActivity screen = (ProtectedActivity)owner;
        screen.dialogs.add(dialog);
        screen.protect(dialog.getWindow());
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        if (covered) return true;
        if (Protection.on(Protection.QUICK) && event.getActionMasked() == MotionEvent.ACTION_POINTER_DOWN
                && event.getPointerCount() == 3) {
            cover(true);
            Protection.quickHome(this);
            return true;
        }
        return super.dispatchTouchEvent(event);
    }

    final void verify(String title, Runnable success, Runnable failure) {
        if (approved != null || isFinishing() || isDestroyed()) return;
        approved = success;
        cancelled = failure;
        try {
            KeyguardManager manager = (KeyguardManager)getSystemService(KEYGUARD_SERVICE);
            if (manager != null && manager.isDeviceSecure()) {
                if (Build.VERSION.SDK_INT >= 29) {
                    modernPrompt(title);
                    return;
                }
                Intent prompt = manager.createConfirmDeviceCredentialIntent(title, "请使用系统锁屏凭据验证");
                if (prompt != null) { startActivityForResult(prompt, CREDENTIAL); return; }
            }
        } catch (RuntimeException unavailable) {
            // Missing or unavailable authentication must never be treated as success.
        }
        Toast.makeText(this, "无法验证，请先在系统设置中配置锁屏密码", Toast.LENGTH_LONG).show();
        complete(false);
    }

    private void modernPrompt(String title) { // api-guard: 29
        BiometricPrompt.Builder builder = new BiometricPrompt.Builder(this).setTitle(title);
        if (Build.VERSION.SDK_INT >= 30) {
            builder.setAllowedAuthenticators(Authenticators.BIOMETRIC_STRONG | Authenticators.DEVICE_CREDENTIAL);
        } else builder.setDeviceCredentialAllowed(true);
        CancellationSignal request = signal = new CancellationSignal();
        builder.build().authenticate(request, getMainExecutor(), new BiometricPrompt.AuthenticationCallback() {
            @Override public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result) {
                if (request == signal) complete(true);
            }
            @Override public void onAuthenticationError(int code, CharSequence reason) {
                if (request == signal) complete(false);
            }
        });
    }

    private void complete(boolean ok) {
        Runnable callback = ok ? approved : cancelled;
        signal = null;
        approved = cancelled = null;
        if (callback != null && !isFinishing() && !isDestroyed()) {
            if (ok) Protection.session.appVerified = true;
            callback.run();
        }
    }

    @Override protected final void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == CREDENTIAL) {
            complete(result == RESULT_OK && approved != null && signal == null);
            return;
        }
        if (Protection.locked() || !contentReady() || staleLibrary()) pendingResult = () -> contentResult(request,result,data);
        else contentResult(request,result,data);
    }
}
