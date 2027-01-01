package com.rita.pdftool;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.widget.Toast;

/** Started explicitly by the player. Stays on the selected episode and never restarts itself. */
public final class VideoListeningService extends Service implements VideoPlayback.Listener, VideoAudioGuard.Callbacks {
    private static final String CHANNEL="video_listening";
    private static final int ID=3108;
    private static VideoListeningService current;
    private final Handler main=new Handler(Looper.getMainLooper());
    private final Runnable stop=() -> finishSession(false);
    private final Runnable checkDeadline=new Runnable() {
        @Override public void run() {
            long remaining=deadline-SystemClock.elapsedRealtime();
            if (remaining<=0) finishSession(false);
            else main.postDelayed(this,Math.min(remaining,30000));
        }
    };
    private final Runnable timeout=() -> fail("无法加载音轨，请返回播放器重试");
    private VideoPlayback playback;
    private VideoAudioGuard guard;
    private VideoHistory history;
    private MediaSession session;
    private PowerManager.WakeLock wake;
    private boolean temporary, save, playing, pausedForFocus, ready, requested;
    private String title;
    private Uri uri, parent;
    private int position,duration,track;
    private float speed;
    private long started,lastSaved,deadline;

    static final class Handoff {
        int position;
        boolean playing;
        long deadline;
    }

    static Handoff take(Uri target) {
        VideoListeningService old=current;
        if (old==null) return null;
        Handoff result=null;
        if (old.uri.equals(target)) {
            result=new Handoff();
            result.position=old.position;
            result.playing=old.requested;
            result.deadline=old.deadline;
        }
        old.finishSession(false);
        return result;
    }

    @Override public IBinder onBind(Intent intent) { return null; }
    @Override public int onStartCommand(Intent intent,int flags,int startId) {
        String action=intent==null ? null : intent.getAction();
        if ("stop".equals(action)) finishSession(false);
        else if ("toggle".equals(action) && playback!=null) control(!requested,false);
        else if ("listen".equals(action) && playback==null) {
            try { begin(intent); }
            catch (RuntimeException | LinkageError problem) { fail("无法启动后台音频"); }
        } else if (playback==null) stopSelf();
        return START_NOT_STICKY;
    }

    private void begin(Intent intent) {
        Prefs.init(this);
        uri=Uri.parse(intent.getStringExtra("source"));
        if (!VideoHistory.isLocalFile(uri) && !VideoHistory.isDocument(uri)) { stopSelf(); return; }
        String dir=intent.getStringExtra("dir");
        parent=dir==null ? null : Uri.parse(dir);
        title=intent.getStringExtra("name");
        position=intent.getIntExtra("at",0);
        duration=intent.getIntExtra("duration",0);
        track=intent.getIntExtra("audio",-1);
        speed=intent.getFloatExtra("speed",1f);
        deadline=intent.getLongExtra("deadline",0);
        temporary=intent.getBooleanExtra(ReadingSession.EXTRA,false);
        save=!temporary && intent.getBooleanExtra("save",false);
        history=new VideoHistory(this);
        requested=true;
        playing=ready=pausedForFocus=false;
        guard=new VideoAudioGuard(this,this);
        wake=((PowerManager)getSystemService(POWER_SERVICE)).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,
                "ReadingRoom:Listening");
        wake.setReferenceCounted(false);
        session=new MediaSession(this,"reading-room-listening");
        session.setCallback(new MediaSession.Callback() {
            @Override public void onPause() { control(false,false); }
            @Override public void onPlay() { control(true,false); }
            @Override public void onStop() { finishSession(false); }
            @Override public void onSeekTo(long ms) {
                if (ready && playback!=null && ms>=0 && ms<duration) playback.seek((int)ms);
            }
        });
        session.setMetadata(new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE,displayTitle())
                .putLong(MediaMetadata.METADATA_KEY_DURATION,duration).build());
        session.setActive(true);
        current=this;
        publish();
        if (!guard.requestFocus()) { fail("当前无法取得音频焦点"); return; }
        guard.registerNoisyReceiver();
        playback=new VideoPlayback(this,uri,title,null,0,0,position,true,speed,this);
        playback.start();
        main.postDelayed(timeout,15000);
        if (deadline>0) main.post(checkDeadline);
    }
    private String displayTitle() { return temporary ? "临时播放" : title; }

    private PendingIntent action(String action,int code) {
        return PendingIntent.getService(this,code,new Intent(this,VideoListeningService.class).setAction(action),
                PendingIntent.FLAG_UPDATE_CURRENT|PendingIntent.FLAG_IMMUTABLE);
    }
    private void publish() {
        if (session==null) return;
        int status=!ready ? PlaybackState.STATE_BUFFERING :
                (requested ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED);
        session.setPlaybackState(new PlaybackState.Builder().setActions(PlaybackState.ACTION_PAUSE|
                PlaybackState.ACTION_PLAY|PlaybackState.ACTION_PLAY_PAUSE|PlaybackState.ACTION_STOP|
                PlaybackState.ACTION_SEEK_TO).setState(status,position,requested ? speed : 0f).build());
        Intent open=VideoActivity.playIntent(this,uri,parent).putExtra(ReadingSession.EXTRA,temporary);
        PendingIntent resume=PendingIntent.getActivity(this,5,open,
                PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
        session.setSessionActivity(resume);
        Notification.Builder b;
        if (Build.VERSION.SDK_INT>=26) { // api-guard: 26
            NotificationManager manager=(NotificationManager)getSystemService(NOTIFICATION_SERVICE);
            manager.createNotificationChannel(new android.app.NotificationChannel(CHANNEL,"后台听视频",NotificationManager.IMPORTANCE_LOW));
            b=new Notification.Builder(this,CHANNEL);
        } else b=new Notification.Builder(this);
        Notification n=b.setContentTitle(displayTitle()).setContentText(ready ? "点按返回视频" : "加载音轨…")
                .setSmallIcon(R.drawable.ic_play).setVisibility(Notification.VISIBILITY_PRIVATE)
                .setContentIntent(resume).setOnlyAlertOnce(true).setShowWhen(false)
                .setOngoing(requested).setDeleteIntent(action("stop",2))
                .addAction(requested ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play,
                        requested ? "暂停" : "播放",action("toggle",1))
                .addAction(android.R.drawable.ic_delete,"停止",action("stop",2))
                .setStyle(new Notification.MediaStyle().setMediaSession(session.getSessionToken())
                        .setShowActionsInCompactView(0,1)).build();
        startForeground(ID,n);
    }

    private void control(boolean play,boolean waitForFocus) {
        if (playback==null) return;
        pausedForFocus=waitForFocus;
        if (play && !guard.requestFocus()) {
            Toast.makeText(this,"暂时无法取得音频焦点",Toast.LENGTH_SHORT).show();
            return;
        }
        main.removeCallbacks(stop);
        if (!play) main.postDelayed(stop, 15*60000L);
        requested=play;
        playback.play(play);
        if (!play) {
            settle(false);
            if (!waitForFocus) guard.abandonFocus();
        }
        publish();
    }
    private void settle(boolean done) {
        if (wake!=null && wake.isHeld()) wake.release();
        long elapsed=started>0 ? Math.max(0,SystemClock.elapsedRealtime()-started) : 0;
        started=0;
        if (!temporary && (elapsed>=1000 || done))
            ReadingStats.record(this,3,uri.toString(),title,System.currentTimeMillis()-elapsed,elapsed/1000,done);
        if (save) history.save(new VideoHistory.Entry(uri,title,done ? 0 : position,duration,done,parent));
    }
    @Override public void onState(VideoPlayback owner,VideoPlayback.State state) {
        if (owner!=playback) return;
        boolean publish=!ready || playing!=state.playing;
        if (!ready) {
            ready=true;
            main.removeCallbacks(timeout);
            if (track>=0 && track<state.audio.size()) playback.selectTrack(false,state.audio.get(track).id);
        }
        position=state.position;
        if (state.duration>0) duration=state.duration;
        playing=state.playing;
        long now=SystemClock.elapsedRealtime();
        if (playing && requested) {
            if (started==0) started=now;
            if (!wake.isHeld()) wake.acquire(6*3600_000L);
            if (now-lastSaved>30000) {
                lastSaved=now;
                if (save) history.save(new VideoHistory.Entry(uri,title,position,duration,false,parent));
            }
        } else if (started>0) settle(false);
        if (publish) publish();
    }
    @Override public void onFailure(VideoPlayback owner,VideoPlayback.Failure error) {
        if (owner==playback) fail("此视频无法在后台播放");
    }
    @Override public void onTitle(VideoPlayback owner,String name) { }
    @Override public void onAspect(VideoPlayback owner,double value) { }
    @Override public void onWaitingForPlay(VideoPlayback owner) { }
    @Override public void onEnd(VideoPlayback owner) { if (owner==playback) finishSession(true); }
    @Override public void onAudioBecomingNoisy() { control(false,false); }
    @Override public void onAudioFocusLost(boolean transientLoss) { control(false,requested && transientLoss); }
    @Override public void onAudioFocusGained() { if (pausedForFocus) control(true,false); }

    private void fail(String reason) {
        Toast.makeText(this,reason,Toast.LENGTH_SHORT).show();
        finishSession(false);
    }
    private void release(boolean done) {
        if (current==this) current=null;
        main.removeCallbacksAndMessages(null);
        if (playback!=null) {
            playback.close();
            playback=null;
            settle(done);
        }
        if (guard!=null) { guard.unregisterNoisyReceiver(); guard.abandonFocus(); }
        if (session!=null) { session.release(); session=null; }
    }
    private void finishSession(boolean done) {
        release(done);
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }
    @Override public void onTaskRemoved(Intent intent) { finishSession(false); }
    @Override public void onDestroy() { release(false); super.onDestroy(); }
}
