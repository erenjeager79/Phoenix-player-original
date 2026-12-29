// SPDX-License-Identifier: Apache-2.0
package in.roomstage.player.dsp;

import in.roomstage.player.NetAudit;

import java.io.Closeable;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.SocketException;

/**
 * A1-7: the only file in the app that opens a socket.
 *
 * <p>That sentence is the design. The project's rule is that playback is provably silent, and a rule you cannot point at
 * is a wish. Gate {@code net.lan.only} scans the sources and fails if a second file ever mentions a socket; gate
 * {@code net.silent} runs a full playback with the satellite off and requires the connection count to be zero. The
 * counter is incremented here, on open, so a satellite session can never be mistaken for silence.</p>
 */
public final class SatelliteNet implements Closeable {

    /** One port for the whole prototype, on the LAN only. */
    public static final int PORT = 47950;

    private final DatagramSocket socket;
    private final byte[] rx = new byte[4096];
    private final DatagramPacket packet = new DatagramPacket(rx, rx.length);

    private SatelliteNet(DatagramSocket s) {
        this.socket = s;
    }

    /** A sending socket: ephemeral port, no listener. */
    public static SatelliteNet openSender() throws SocketException {
        DatagramSocket s = new DatagramSocket();
        s.setBroadcast(true);
        NetAudit.attempted("satellite sender on UDP " + s.getLocalPort());
        return new SatelliteNet(s);
    }

    /** A receiving socket bound to the satellite port. */
    public static SatelliteNet openReceiver(int port) throws SocketException {
        DatagramSocket s = new DatagramSocket(null);
        s.setReuseAddress(true);
        s.bind(new java.net.InetSocketAddress(port));
        NetAudit.attempted("satellite receiver bound to UDP " + port);
        return new SatelliteNet(s);
    }

    public void send(byte[] data, int len, String host, int port) throws IOException {
        InetAddress to = InetAddress.getByName(host);
        socket.send(new DatagramPacket(data, len, to, port));
    }

    /** Waits up to {@code timeoutMs}. Returns the datagram length, or -1 on timeout. */
    public int receive(long timeoutMs) throws IOException {
        socket.setSoTimeout((int) Math.max(1, timeoutMs));
        try {
            socket.receive(packet);
            return packet.getLength();
        } catch (java.net.SocketTimeoutException e) {
            return -1;
        }
    }

    public byte[] buffer() {
        return rx;
    }

    @Override public void close() {
        socket.close();
    }
}
