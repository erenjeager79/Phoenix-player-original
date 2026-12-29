// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player.video.breath;

/**
 * 0.13.0 step A: one frame clock for every per-frame animation in the player.
 *
 * <p>Before this class each effect that wanted frames asked for them itself, which is how a player ends up with three
 * independent {@code postInvalidate} loops running while the picture is not even changing. The rule this enforces is:
 * <b>exactly one callback in flight, ever</b>, and it stops the moment the last client leaves.</p>
 *
 * <p>Android-free on purpose: the Choreographer lives behind {@link Host}, so the host suite drives this class with a
 * fake clock and proves the "one in flight" rule instead of trusting it. The tick allocates nothing — the {@link Runnable}
 * is created once in the constructor and the client slots are preallocated.</p>
 */
public final class FramePump {

    /** The clock. Android passes the Choreographer; the host suite passes a queue. */
    public interface Host {
        void postFrame(Runnable r);

        void cancelFrame();
    }

    private final Host host;
    private final String[] ids;
    private final Runnable[] clients;
    private final boolean[] live;
    private final Runnable tick = this::onFrame;

    private boolean scheduled;
    private long frames, posts, cancels;
    private String lastError;

    public FramePump(Host host, int capacity) {
        if (host == null) throw new IllegalArgumentException("host");
        if (capacity < 1 || capacity > 8) throw new IllegalArgumentException("capacity " + capacity);
        this.host = host;
        this.ids = new String[capacity];
        this.clients = new Runnable[capacity];
        this.live = new boolean[capacity];
    }

    /** @return false when the id is null, already present, or the pump is full. Never throws. */
    public boolean add(String id, Runnable r) {
        if (id == null || r == null) return false;
        for (int i = 0; i < ids.length; i++) if (live[i] && id.equals(ids[i])) return false;
        for (int i = 0; i < ids.length; i++) {
            if (!live[i]) {
                ids[i] = id;
                clients[i] = r;
                live[i] = true;
                schedule();
                return true;
            }
        }
        return false;
    }

    /** @return true if the id was present. Stops the clock when the last client leaves. */
    public boolean remove(String id) {
        if (id == null) return false;
        for (int i = 0; i < ids.length; i++) {
            if (live[i] && id.equals(ids[i])) {
                live[i] = false;
                clients[i] = null;
                ids[i] = null;
                if (count() == 0 && scheduled) {
                    scheduled = false;
                    cancels++;
                    host.cancelFrame();
                }
                return true;
            }
        }
        return false;
    }

    public void stop() {
        for (int i = 0; i < live.length; i++) { live[i] = false; clients[i] = null; ids[i] = null; }
        if (scheduled) { scheduled = false; cancels++; host.cancelFrame(); }
    }

    public boolean isRunning() { return count() > 0; }

    public int count() {
        int n = 0;
        for (boolean b : live) if (b) n++;
        return n;
    }

    public long frames() { return frames; }

    public long posts() { return posts; }

    public long cancels() { return cancels; }

    /** The last client exception, or null. Recorded rather than swallowed: a client that dies every frame must be
     *  visible in the Details report, not silently absent from the animation. */
    public String lastError() { return lastError; }

    /** Called by the host when the frame arrives. One client throwing cannot stop the others. */
    private void onFrame() {
        scheduled = false;
        frames++;
        for (int i = 0; i < live.length; i++) {
            if (!live[i]) continue;
            Runnable r = clients[i];
            if (r == null) continue;
            try {
                r.run();
            } catch (Throwable t) {
                lastError = ids[i] + ": " + t.getClass().getSimpleName() + (t.getMessage() == null ? "" : " " + t.getMessage());
            }
        }
        if (count() > 0) schedule();
    }

    private void schedule() {
        if (scheduled) return;
        scheduled = true;
        posts++;
        host.postFrame(tick);
    }
}
