package com.rita.pdftool;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.os.Build;

/**
 * 视频播放器的音频焦点管理与耳机断开（{@code ACTION_AUDIO_BECOMING_NOISY}）防护。
 *
 * <p>严格按 API 级别隔离高版本系统接口，兼容 Android 7.0（API 24）及以上。
 */
final class VideoAudioGuard {

    interface Callbacks {
        void onAudioBecomingNoisy();
        void onAudioFocusLost(boolean transientLoss);
        void onAudioFocusGained();
    }

    private final Context context;
    private final AudioManager audioManager;
    private final Callbacks callbacks;
    private boolean hasFocus;
    private boolean noisyRegistered;
    private Object focusRequest;

    private final AudioManager.OnAudioFocusChangeListener focusListener = this::onFocusChange;

    private void onFocusChange(int change) {
        switch (change) {
            case AudioManager.AUDIOFOCUS_LOSS:
                hasFocus = false;
                callbacks.onAudioFocusLost(false);
                break;
            case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT:
            case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK:
                callbacks.onAudioFocusLost(true);
                break;
            case AudioManager.AUDIOFOCUS_GAIN:
                hasFocus = true;
                callbacks.onAudioFocusGained();
                break;
            default:
                break;
        }
    }

    private final BroadcastReceiver noisyReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent intent) {
            if (intent != null && AudioManager.ACTION_AUDIO_BECOMING_NOISY.equals(intent.getAction())) {
                callbacks.onAudioBecomingNoisy();
            }
        }
    };

    VideoAudioGuard(Context context, Callbacks callbacks) {
        this.context = context;
        this.audioManager = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
        this.callbacks = callbacks;
    }

    boolean requestFocus() {
        if (audioManager == null) return true;
        if (hasFocus) return true;
        int result;
        if (Build.VERSION.SDK_INT >= 26) {
            Object req = Api26.build(focusListener);
            focusRequest = req;
            result = Api26.request(audioManager, req);
        } else {
            result = requestLegacy(audioManager, focusListener);
        }
        hasFocus = (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED);
        return hasFocus;
    }

    void abandonFocus() {
        if (audioManager == null || !hasFocus) return;
        hasFocus = false;
        if (Build.VERSION.SDK_INT >= 26 && focusRequest != null) {
            Api26.abandon(audioManager, focusRequest);
        } else {
            abandonLegacy(audioManager, focusListener);
        }
    }

    void registerNoisyReceiver() {
        if (noisyRegistered) return;
        IntentFilter filter = new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                Api33.register(context, noisyReceiver, filter);
            } else {
                context.registerReceiver(noisyReceiver, filter);
            }
            noisyRegistered = true;
        } catch (RuntimeException ignored) { }
    }

    void unregisterNoisyReceiver() {
        if (!noisyRegistered) return;
        noisyRegistered = false;
        try {
            context.unregisterReceiver(noisyReceiver);
        } catch (IllegalArgumentException ignored) { }
    }

    @SuppressWarnings("deprecation")
    private static int requestLegacy(AudioManager am, AudioManager.OnAudioFocusChangeListener listener) {
        return am.requestAudioFocus(listener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN);
    }

    @SuppressWarnings("deprecation")
    private static void abandonLegacy(AudioManager am, AudioManager.OnAudioFocusChangeListener listener) {
        am.abandonAudioFocus(listener);
    }

    private static final class Api26 {
        // api-guard: 26
        static Object build(AudioManager.OnAudioFocusChangeListener listener) {
            AudioAttributes attrs = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                    .build();
            // api-guard: 26
            return new android.media.AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                    .setAudioAttributes(attrs)
                    .setWillPauseWhenDucked(true)
                    .setOnAudioFocusChangeListener(listener)
                    .build();
        }

        // api-guard: 26
        static int request(AudioManager am, Object req) {
            return am.requestAudioFocus((android.media.AudioFocusRequest) req);
        }

        // api-guard: 26
        static void abandon(AudioManager am, Object req) {
            am.abandonAudioFocusRequest((android.media.AudioFocusRequest) req);
        }
    }

    private static final class Api33 {
        // api-guard: 33
        static void register(Context context, BroadcastReceiver receiver, IntentFilter filter) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED);
        }
    }
}
