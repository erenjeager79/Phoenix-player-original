// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.media.MediaMetadata;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.IBinder;
import androidx.media3.common.Player;
import androidx.media3.exoplayer.ExoPlayer;

/**
 * Background playback (opt-in, Settings "Background playback"). A media-playback foreground service with a standard
 * media notification and an Android MediaSession (lock screen, headset buttons, Bluetooth controls). It only drives the
 * player that PlayerActivity owns; audio continues through the same RoomStage chain. Framework classes only (no extra
 * libraries). No network, no data collection.
 */
public final class PlaybackService extends Service {
    static final String ACTION_START = "in.roomstage.player.START", ACTION_TOGGLE = "in.roomstage.player.TOGGLE",
        ACTION_BACK = "in.roomstage.player.BACK", ACTION_FWD = "in.roomstage.player.FWD", ACTION_STOP = "in.roomstage.player.STOP";
    private static final String CHANNEL = "playback";
    private static final int ID = 1;

    /** Set by PlayerActivity (main thread only). */
    static ExoPlayer player;
    static String title = "Phoenix Player";
    static PlaybackService instance;

    private MediaSession session;
    private boolean foreground;
    private final Player.Listener listener = new Player.Listener() {
        @Override public void onEvents(Player p, Player.Events e) { update(); }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        NotificationManager nm = getSystemService(NotificationManager.class);
        NotificationChannel ch = new NotificationChannel(CHANNEL, "Playback", NotificationManager.IMPORTANCE_LOW);
        ch.setShowBadge(false);
        nm.createNotificationChannel(ch);
        session = new MediaSession(this, "PhoenixPlayer");
        session.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { if (player != null) player.play(); }
            @Override public void onPause() { if (player != null) player.pause(); }
            @Override public void onSeekTo(long pos) { if (player != null) player.seekTo(pos); }
            @Override public void onFastForward() { seekBy(10000); }
            @Override public void onRewind() { seekBy(-10000); }
            @Override public void onSkipToNext() { seekBy(10000); }
            @Override public void onSkipToPrevious() { seekBy(-10000); }
            @Override public void onStop() { stopPlayback(); }
        });
        session.setSessionActivity(openApp());
        session.setActive(true);
    }

    private PendingIntent openApp() {
        Intent i = new Intent(this, PlayerActivity.class).setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        return PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private PendingIntent action(String a, int code) {
        return PendingIntent.getService(this, code, new Intent(this, PlaybackService.class).setAction(a), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private static void seekBy(long ms) {
        if (player != null) player.seekTo(Math.max(0, player.getCurrentPosition() + ms));
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String a = intent != null ? intent.getAction() : null;
        if (ACTION_TOGGLE.equals(a) && player != null) { if (player.isPlaying()) player.pause(); else player.play(); }
        else if (ACTION_BACK.equals(a)) seekBy(-10000);
        else if (ACTION_FWD.equals(a)) seekBy(10000);
        else if (ACTION_STOP.equals(a)) { stopPlayback(); return START_NOT_STICKY; }
        if (player == null) { stopSelf(); return START_NOT_STICKY; }
        player.removeListener(listener);
        player.addListener(listener);
        update();
        return START_NOT_STICKY;
    }

    private void stopPlayback() {
        if (player != null) player.pause();
        shutdown();
    }

    /** Called by the activity when it is closed or background playback is switched off. */
    void shutdown() {
        if (player != null) player.removeListener(listener);
        stopForeground(STOP_FOREGROUND_REMOVE);
        foreground = false;
        stopSelf();
    }

    private void update() {
        ExoPlayer p = player;
        if (p == null) return;
        boolean playing = p.isPlaying() || (p.getPlayWhenReady() && p.getPlaybackState() == Player.STATE_BUFFERING);
        long actions = PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE | PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_SEEK_TO
            | PlaybackState.ACTION_FAST_FORWARD | PlaybackState.ACTION_REWIND | PlaybackState.ACTION_STOP;
        session.setPlaybackState(new PlaybackState.Builder().setActions(actions)
            .setState(playing ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED, p.getCurrentPosition(), playing ? p.getPlaybackParameters().speed : 0f).build());
        session.setMetadata(new MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, title)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, "Phoenix Player").putLong(MediaMetadata.METADATA_KEY_DURATION, Math.max(0, p.getDuration())).build());
        Notification n = new Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(title)
            .setContentText(playing ? "Playing in background" : "Paused")
            .setContentIntent(openApp())
            .setDeleteIntent(action(ACTION_STOP, 5))
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOngoing(playing)
            .addAction(new Notification.Action.Builder(Icon.createWithResource(this, android.R.drawable.ic_media_rew), "−10 s", action(ACTION_BACK, 2)).build())
            .addAction(new Notification.Action.Builder(Icon.createWithResource(this, playing ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play), playing ? "Pause" : "Play", action(ACTION_TOGGLE, 3)).build())
            .addAction(new Notification.Action.Builder(Icon.createWithResource(this, android.R.drawable.ic_media_ff), "+10 s", action(ACTION_FWD, 4)).build())
            .setStyle(new Notification.MediaStyle().setMediaSession(session.getSessionToken()).setShowActionsInCompactView(0, 1, 2))
            .build();
        if (playing) {
            try {
                if (Build.VERSION.SDK_INT >= 29) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
                else startForeground(ID, n);
                foreground = true;
            } catch (RuntimeException e) {
                // Android 12+ can refuse a foreground start from the background (e.g. some resume paths). Playback continues;
                // the notification is still posted, only the "keep alive" guarantee is missing.
                getSystemService(NotificationManager.class).notify(ID, n);
            }
        } else {
            if (foreground) { stopForeground(STOP_FOREGROUND_DETACH); foreground = false; }
            getSystemService(NotificationManager.class).notify(ID, n);
        }
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        // Swiping the app away from Recents stops playback (no hidden background audio).
        stopPlayback();
    }

    @Override
    public void onDestroy() {
        if (player != null) player.removeListener(listener);
        session.setActive(false);
        session.release();
        getSystemService(NotificationManager.class).cancel(ID);
        if (instance == this) instance = null;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) { return null; }
}
