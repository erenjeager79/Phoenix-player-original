// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player;

import in.roomstage.player.dsp.SatelliteLink;
import in.roomstage.player.dsp.SatelliteNet;
import in.roomstage.player.dsp.SatelliteTap;

import java.util.Locale;

/**
 * A1-7 "Satellite Surrounds" -- the prototype, behind a switch, off by default.
 *
 * <p>Two roles, one class. As <b>master</b> it taps the two rear channels out of the audio thread into a ring and sends
 * them as datagrams carrying the master's timestamp. As <b>satellite</b> it receives those datagrams, estimates the clock
 * offset, holds a 60 ms playout buffer and hands the blocks to a sink. Both roles live on their own threads, so neither
 * the audio callback nor the render loop can ever wait for a network.</p>
 *
 * <p>This is a laboratory feature and the app says so wherever it appears. It is the one thing in Phoenix that opens a
 * socket, it does so only when the user turns it on, and the honest limit is stated with it: sync was measured in one
 * simulated process at 5 ms worst error; two real phones over Wi-Fi is a test only a room can run.</p>
 */
public final class SatelliteLab {

    /** Where decoded rear blocks go. Implemented by the audio sink on a satellite phone. */
    public interface Sink {
        void play(float[] block, int frames);
    }

    private final SatelliteTap tap = new SatelliteTap();
    private volatile boolean running;
    private volatile Thread master, slave;
    private volatile long sent, sendErrors, played;
    private volatile String status = "off";
    private volatile Sink sink;

    public SatelliteTap tap() {
        return tap;
    }

    public void setSink(Sink s) {
        sink = s;
    }

    /** Master: send the rear pair to {@code host:port}. */
    public void startMaster(String host, int port) {
        stop();
        running = true;
        status = "sending the rear pair to " + host + ":" + port;
        master = new Thread(new Runnable() {
            @Override public void run() {
                SatelliteNet net;
                try {
                    net = SatelliteNet.openSender();
                } catch (Exception e) {
                    status = "could not open the sending socket: " + e.getMessage();
                    running = false;
                    return;
                }
                float[] block = new float[SatelliteTap.BLOCK_FRAMES * 2];
                byte[] packet = new byte[SatelliteLink.HEADER + SatelliteTap.BLOCK_FRAMES * 2 * 2];
                long seq = 0;
                try {
                    while (running) {
                        int frames = tap.read(block);
                        if (frames < 0) {
                            Thread.sleep(2);
                            continue;
                        }
                        byte[] out = SatelliteLink.build(block, frames, 2, seq++, System.currentTimeMillis(), packet);
                        packet = out.length == packet.length ? packet : out;
                        try {
                            net.send(out, out.length, host, port);
                            sent++;
                        } catch (Exception e) {
                            sendErrors++;
                            status = "send failed: " + e.getMessage();
                        }
                    }
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                } finally {
                    net.close();
                }
            }
        }, "satellite-master");
        master.setDaemon(true);
        master.start();
    }

    /** Satellite: receive, place in the playout window, and play through the sink. */
    public void startSatellite(int port) {
        stop();
        running = true;
        status = "listening for the rear pair on UDP " + port;
        slave = new Thread(new Runnable() {
            @Override public void run() {
                SatelliteNet net;
                try {
                    net = SatelliteNet.openReceiver(port);
                } catch (Exception e) {
                    status = "could not bind UDP " + port + ": " + e.getMessage();
                    running = false;
                    return;
                }
                SatelliteLink.Receiver rx = new SatelliteLink.Receiver();
                float[] block = new float[SatelliteLink.MAX_FRAMES * 2];
                byte[] copy = new byte[4096];
                try {
                    while (running) {
                        int len = net.receive(20);
                        if (len <= 0) continue;
                        System.arraycopy(net.buffer(), 0, copy, 0, len);
                        if (rx.accept(copy, len, System.currentTimeMillis(), block)) {
                            SatelliteLink.Packet p = new SatelliteLink.Packet();
                            SatelliteLink.parse(copy, len, p);
                            Sink s = sink;
                            if (s != null) s.play(block, p.frames);
                            played++;
                        }
                        status = rx.line();
                    }
                } catch (Exception e) {
                    if (running) status = "receive failed: " + e.getMessage();
                } finally {
                    net.close();
                }
            }
        }, "satellite-slave");
        slave.setDaemon(true);
        slave.start();
    }

    public void stop() {
        running = false;
        Thread m = master, s = slave;
        master = null;
        slave = null;
        if (m != null) m.interrupt();
        if (s != null) s.interrupt();
        status = "off";
    }

    public boolean running() {
        return running;
    }

    public String line() {
        return String.format(Locale.US, "%s \u00b7 %d blocks sent, %d send errors, %d played, tap drops %d (of %d written)",
            status, sent, sendErrors, played, tap.drops(), tap.writes());
    }

    public long sent() {
        return sent;
    }

    public long tapDrops() {
        return tap.drops();
    }
}
