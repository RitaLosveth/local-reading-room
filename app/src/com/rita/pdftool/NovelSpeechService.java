package com.rita.pdftool;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.Voice;
import android.widget.Toast;

import java.lang.ref.WeakReference;
import java.util.Locale;
import java.util.Set;

/** 一次只向已安装的本地语音提交一小段。正文不放入 Intent、通知或日志。 */
public final class NovelSpeechService extends Service implements VideoAudioGuard.Callbacks {
    private static final String CHANNEL = "novel_speech";
    private static final int ID = 3110;
    private static NovelSpeechService current;
    private static Request pending;
    private static int ticket;

    private static final class Request {
        final WeakReference<NovelActivity> reader;
        final NovelSource source;
        final String path, name;
        final Locale locale;
        final int id;
        int chapter, offset;
        float speed;
        int minutes;
        Request(NovelActivity host, NovelSource source, String path, String name,
                int chapter, int offset, Locale locale, float speed, int minutes) {
            reader = new WeakReference<>(host);
            this.source = source;
            this.path = path;
            this.name = name;
            this.chapter = chapter;
            this.offset = offset;
            this.locale = locale;
            this.speed = speed;
            this.minutes = minutes;
            id = ++ticket;
        }
    }

    static void start(NovelActivity host, NovelSource book, String path, String name,
                      int chapter, int offset, Locale locale, float speed, int minutes) {
        stopReading();
        pending = new Request(host, book, path, name, chapter, offset, locale, speed, minutes);
        Intent start = new Intent(host, NovelSpeechService.class).setAction("start").putExtra("job", pending.id);
        try {
            if (Build.VERSION.SDK_INT >= 26) host.startForegroundService(start); // api-guard: 26
            else host.startService(start);
        } catch (RuntimeException e) {
            pending = null;
            host.toast("无法启动朗读，请在前台重试");
        }
    }

    static boolean active(String path) {
        return path != null && ((current != null && path.equals(current.job.path))
                || (pending != null && path.equals(pending.path)));
    }

    static boolean playing() { return current != null && current.playing; }
    static void toggle() { if (current != null) current.control(!current.playing, false); }
    static void stopReading(String path) { if (active(path)) stopReading(); }
    static void stopReading() {
        pending = null;
        if (current != null) current.finish(null);
    }
    static void setSpeed(float speed) {
        if (current == null) return;
        current.job.speed = speed;
        if (current.ready) current.tts.setSpeechRate(speed);
        current.publish();
    }
    static void setTimer(int minutes) {
        if (current == null) return;
        current.job.minutes = minutes;
        current.armTimer();
        current.publish();
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable timeout = () -> finish("本地语音未响应，请检查系统语音设置");
    private final Runnable stopPaused = () -> finish(null);
    private final Runnable timer = new Runnable() {
        @Override public void run() {
            long left = deadline - SystemClock.elapsedRealtime();
            if (left <= 0) finish("朗读定时结束");
            else main.postDelayed(this, Math.min(30000L, left));
        }
    };
    private TextToSpeech tts;
    private VideoAudioGuard guard;
    private MediaSession session;
    private PowerManager.WakeLock wake;
    private Request job;
    private long deadline;
    private String utterance;
    private int seq, next;
    private boolean ready, playing, resumeOnFocus;

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? "" : intent.getAction();
        if ("start".equals(action) && pending != null && pending.id == intent.getIntExtra("job", -1)) {
            job = pending;
            pending = null;
            current = this;
            try { begin(); }
            catch (RuntimeException | LinkageError e) { finish("此设备无法启动本地朗读"); }
        } else if ("toggle".equals(action) && job != null) control(!playing, false);
        else if ("stop".equals(action) || job == null) finish(null);
        return START_NOT_STICKY;
    }

    private void begin() {
        guard = new VideoAudioGuard(this, this);
        session = new MediaSession(this, "novel-read-aloud");
        session.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { control(true, false); }
            @Override public void onPause() { control(false, false); }
            @Override public void onStop() { finish(null); }
        });
        session.setActive(true);
        wake = ((PowerManager) getSystemService(POWER_SERVICE)).newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK, "ReadingRoom:ReadAloud");
        wake.setReferenceCounted(false);
        playing = true;
        publish();
        armTimer();
        guard.registerNoisyReceiver();
        main.postDelayed(timeout, 15000);
        Request initial = job;
        tts = new TextToSpeech(this, status -> main.post(() -> {
            if (job != initial) return;
            try { initialized(status); }
            catch (RuntimeException e) { finish("无法加载离线语音，请检查系统语音设置"); }
        }));
    }

    private void initialized(int status) {
        main.removeCallbacks(timeout);
        if (status != TextToSpeech.SUCCESS) { finish("请先安装并启用系统文字转语音引擎"); return; }
        Set<Voice> voices = tts.getVoices();
        Voice chosen = null;
        int score = -1;
        if (voices != null) for (Voice voice : voices) {
            if (voice == null || voice.isNetworkConnectionRequired()
                    || !job.locale.getLanguage().equals(voice.getLocale().getLanguage())
                    || (voice.getFeatures() != null && voice.getFeatures().contains(
                        TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED))) continue;
            int rank = voice.getQuality() + (voice.getLocale().getCountry().equals(job.locale.getCountry()) ? 1000 : 0);
            if (rank > score) { score = rank; chosen = voice; }
        }
        if (chosen == null || tts.setVoice(chosen) != TextToSpeech.SUCCESS || !chosen.equals(tts.getVoice())) {
            finish("缺少可用的" + job.locale.getDisplayLanguage(Locale.CHINESE) + "离线语音，请先在系统文字转语音设置中安装");
            return;
        }
        tts.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build());
        tts.setSpeechRate(job.speed);
        tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
            public void onStart(String id) {
                main.post(() -> {
                    if (!id.equals(utterance) || job == null) return;
                    NovelActivity host = job.reader.get();
                    if (host != null) host.spoken(job.source, job.chapter, job.offset);
                });
            }
            public void onDone(String id) {
                main.post(() -> {
                    if (job == null || !playing || !id.equals(utterance)) return;
                    job.offset = next;
                    utterance = null;
                    speak();
                });
            }
            public void onError(String id) {
                main.post(() -> { if (id.equals(utterance)) finish("系统语音无法朗读，请检查离线语音包"); });
            }
        });
        ready = true;
        control(playing, false);
    }

    private void speak() {
        if (job == null || !playing || !ready) return;
        if (deadline > 0 && SystemClock.elapsedRealtime() >= deadline) { finish("朗读定时结束"); return; }
        int previous = job.chapter;
        while (job.chapter < job.source.chapterCount()) {
            String body = job.source.text(job.chapter);
            while (job.offset < body.length() && Character.isWhitespace(body.charAt(job.offset))) job.offset++;
            if (job.offset < body.length()) {
                if (previous != job.chapter) publish();
                next = NovelAnalysis.speechEnd(body, job.offset);
                utterance = "speech-" + job.id + "-" + ++seq;
                main.removeCallbacks(timeout);
                main.postDelayed(timeout, 180000);
                if (tts.speak(body.substring(job.offset, next), TextToSpeech.QUEUE_FLUSH, null, utterance)
                        != TextToSpeech.SUCCESS) finish("朗读失败，请检查本地语音包");
                return;
            }
            if (job.minutes == -1) { finish("已读到本章末尾"); return; }
            job.chapter++;
            job.offset = 0;
        }
        finish("已朗读到全书末尾");
    }

    private void armTimer() {
        main.removeCallbacks(timer);
        deadline = job.minutes > 0 ? SystemClock.elapsedRealtime() + job.minutes * 60000L : 0;
        if (deadline != 0) main.post(timer);
    }

    private void control(boolean play, boolean focusLoss) {
        if (job == null) return;
        resumeOnFocus = focusLoss;
        main.removeCallbacks(stopPaused);
        playing = play;
        if (play && ready) {
            if (!guard.requestFocus()) { finish("暂时无法取得音频焦点"); return; }
            wake.acquire(6 * 3600000L);
            if (utterance == null) speak();
        } else if (!play) {
            if (ready) {
                main.removeCallbacks(timeout);
                utterance = null;
                tts.stop();
            }
            if (wake.isHeld()) wake.release();
            if (!focusLoss) guard.abandonFocus();
            main.postDelayed(stopPaused, 15 * 60000L);
        }
        if (job != null) publish();
    }

    private PendingIntent action(String action, int id) {
        return PendingIntent.getService(this, id, new Intent(this, NovelSpeechService.class).setAction(action),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private void publish() {
        int state = !ready ? PlaybackState.STATE_BUFFERING :
                playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED;
        session.setPlaybackState(new PlaybackState.Builder().setActions(PlaybackState.ACTION_PAUSE |
                PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_STOP)
                .setState(state, PlaybackState.PLAYBACK_POSITION_UNKNOWN, playing ? job.speed : 0).build());
        Notification.Builder builder;
        if (Build.VERSION.SDK_INT >= 26) { // api-guard: 26
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            nm.createNotificationChannel(new android.app.NotificationChannel(CHANNEL, "小说朗读",
                    NotificationManager.IMPORTANCE_LOW));
            builder = new Notification.Builder(this, CHANNEL);
        } else builder = new Notification.Builder(this);
        String detail = !ready ? "正在加载本地语音…" : (playing ? "正在朗读" : "已暂停")
                + " · 第 " + (job.chapter + 1) + " 章";
        startForeground(ID, builder.setSmallIcon(R.drawable.ic_play).setContentTitle(job.name)
                .setContentText(detail).setOnlyAlertOnce(true).setVisibility(Notification.VISIBILITY_PRIVATE)
                .setShowWhen(false).setOngoing(playing).setDeleteIntent(action("stop", 2))
                .addAction(playing ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play,
                        playing ? "暂停" : "继续", action("toggle", 1))
                .addAction(android.R.drawable.ic_delete, "停止", action("stop", 2))
                .setStyle(new Notification.MediaStyle().setMediaSession(session.getSessionToken())
                        .setShowActionsInCompactView(0, 1)).build());
    }

    @Override public void onAudioBecomingNoisy() { control(false, false); }
    @Override public void onAudioFocusLost(boolean temporary) { control(false, playing && temporary); }
    @Override public void onAudioFocusGained() { if (resumeOnFocus) control(true, false); }

    private void finish(String message) {
        if (message != null && job != null) Toast.makeText(this, message, Toast.LENGTH_LONG).show();
        release();
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    private void release() {
        if (current == this) current = null;
        job = null;
        utterance = null;
        playing = ready = resumeOnFocus = false;
        main.removeCallbacksAndMessages(null);
        if (tts != null) { tts.stop(); tts.shutdown(); tts = null; }
        if (wake != null && wake.isHeld()) wake.release();
        if (guard != null) { guard.unregisterNoisyReceiver(); guard.abandonFocus(); guard = null; }
        if (session != null) { session.release(); session = null; }
    }
    @Override public void onTaskRemoved(Intent root) { finish(null); }
    @Override public void onDestroy() { release(); super.onDestroy(); }
}
