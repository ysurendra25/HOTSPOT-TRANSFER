package com.pocketbridge;

import java.net.DatagramPacket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.nio.charset.StandardCharsets;
import java.util.Enumeration;
import java.util.Locale;
import java.util.function.Supplier;

/**
 * Answers mDNS queries for {@code pocketbridge.local} with this phone's
 * hotspot/LAN address, so the laptop can open
 * {@code http://pocketbridge.local:43117} instead of a numeric address —
 * the same pattern as TwinDesk Web's {@code twindesk.local}.
 *
 * <p>Only type-A queries for the exact name (or a sub-name of it) are
 * answered; everything else on the multicast group is ignored. The packet
 * helpers are pure byte math so they are unit tested without a network,
 * and the socket loop is started and stopped by the share service.
 */
final class MdnsResponder {
    static final String HOSTNAME = "pocketbridge.local";
    static final String MULTICAST_ADDRESS = "224.0.0.251";
    static final int MULTICAST_PORT = 5353;
    private static final int TYPE_A = 1;
    private static final int CLASS_IN = 1;
    private static final int TTL_SECONDS = 120;

    private final Supplier<String> addressSupplier;
    private volatile boolean running;
    private Thread thread;
    private MulticastSocket socket;

    MdnsResponder(Supplier<String> addressSupplier) {
        this.addressSupplier = addressSupplier;
    }

    synchronized void start() {
        if (running) return;
        try {
            socket = new MulticastSocket(null);
            socket.setReuseAddress(true);
            socket.bind(new InetSocketAddress(MULTICAST_PORT));
            InetAddress group = InetAddress.getByName(MULTICAST_ADDRESS);
            InetSocketAddress groupAddress = new InetSocketAddress(group, MULTICAST_PORT);
            // Join on every up IPv4 interface (hotspot first is not knowable
            // here); a failed join on one interface leaves the others.
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            while (interfaces != null && interfaces.hasMoreElements()) {
                NetworkInterface network = interfaces.nextElement();
                try {
                    if (network.isUp() && !network.isLoopback()) {
                        socket.joinGroup(groupAddress, network);
                    }
                } catch (Exception ignored) {
                    // Another interface may still work.
                }
            }
            try {
                socket.joinGroup(group);
            } catch (Exception ignored) { }
        } catch (Exception failed) {
            // mDNS is a convenience: the numeric link keeps working without it.
            android.util.Log.w("PocketBridge", "mDNS responder could not start", failed);
            socket = null;
            return;
        }
        running = true;
        thread = new Thread(this::serve, "PocketBridge-mdns");
        thread.setDaemon(true);
        thread.start();
    }

    synchronized void stop() {
        running = false;
        if (socket != null) {
            try { socket.close(); } catch (Exception ignored) { }
            socket = null;
        }
        thread = null;
    }

    private void serve() {
        byte[] buffer = new byte[2048];
        while (running) {
            DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
            try {
                socket.receive(packet);
            } catch (Exception closed) {
                return;
            }
            String address = addressSupplier == null ? null : addressSupplier.get();
            byte[] response = buildResponse(packet.getData(), packet.getLength(), address);
            if (response == null) continue;
            try {
                DatagramPacket reply = new DatagramPacket(response, response.length,
                        InetAddress.getByName(MULTICAST_ADDRESS), MULTICAST_PORT);
                socket.send(reply);
            } catch (Exception ignored) {
                // The next query gets another chance; the numeric link still works.
            }
        }
    }

    /** True when this is a DNS query for an A record of our hostname (or a sub-name). */
    static boolean isOurQuery(byte[] data, int length) {
        return questionName(data, length) != null;
    }

    /**
     * Builds the response packet for a query, or null when the packet is not
     * a query for our name or the address is not a usable IPv4 literal.
     */
    static byte[] buildResponse(byte[] query, int length, String ipv4) {
        if (query == null || length < 12) return null;
        ParsedQuestion question = parseQuestion(query, length);
        if (question == null) return null;
        byte[] ip = parseIpv4(ipv4);
        if (ip == null) return null;

        int questionBytes = question.endOffset - 12;
        byte[] response = new byte[12 + questionBytes + 16];
        // Header: same id, QR + authoritative-answer, QDCOUNT=1, ANCOUNT=1.
        response[0] = query[0];
        response[1] = query[1];
        response[2] = (byte) 0x84;
        response[3] = 0x00;
        response[4] = 0;
        response[5] = 1;
        response[6] = 0;
        response[7] = 1;
        response[8] = 0;
        response[9] = 0;
        response[10] = 0;
        response[11] = 0;
        System.arraycopy(query, 12, response, 12, questionBytes);
        int at = 12 + questionBytes;
        response[at] = (byte) 0xC0;          // compression pointer to the question name
        response[at + 1] = 0x0C;
        response[at + 2] = 0;
        response[at + 3] = TYPE_A;
        response[at + 4] = 0;
        response[at + 5] = CLASS_IN;
        response[at + 6] = (byte) (TTL_SECONDS >>> 24);
        response[at + 7] = (byte) (TTL_SECONDS >>> 16);
        response[at + 8] = (byte) (TTL_SECONDS >>> 8);
        response[at + 9] = (byte) TTL_SECONDS;
        response[at + 10] = 0;
        response[at + 11] = 4;
        System.arraycopy(ip, 0, response, at + 12, 4);
        return response;
    }

    private static final class ParsedQuestion {
        final int endOffset;
        ParsedQuestion(int endOffset) { this.endOffset = endOffset; }
    }

    private static String questionName(byte[] data, int length) {
        ParsedQuestion parsed = parseQuestion(data, length);
        if (parsed == null) return null;
        StringBuilder name = new StringBuilder();
        int offset = 12;
        while (offset < length) {
            int labelLength = data[offset] & 0xFF;
            if (labelLength == 0) break;
            if ((labelLength & 0xC0) != 0 || offset + 1 + labelLength > length) return null;
            if (name.length() > 0) name.append('.');
            name.append(new String(data, offset + 1, labelLength, StandardCharsets.UTF_8));
            offset += 1 + labelLength;
        }
        return name.toString().toLowerCase(Locale.ROOT);
    }

    private static ParsedQuestion parseQuestion(byte[] data, int length) {
        if (data == null || length < 12) return null;
        int flagsHigh = data[2] & 0xFF;
        if ((flagsHigh & 0x80) != 0) return null;              // a response, not a query
        int questionCount = ((data[4] & 0xFF) << 8) | (data[5] & 0xFF);
        if (questionCount < 1) return null;
        String name = questionNameLength(data, length);
        if (name == null) return null;
        if (!(name.equals(HOSTNAME) || name.endsWith("." + HOSTNAME))) return null;
        int offset = 12 + nameWireLength(data, length);
        if (offset + 4 > length) return null;
        int type = ((data[offset] & 0xFF) << 8) | (data[offset + 1] & 0xFF);
        if (type != TYPE_A) return null;
        return new ParsedQuestion(offset + 4);
    }

    private static String questionNameLength(byte[] data, int length) {
        // Length-only walk: returns the lower-cased name without building it twice.
        StringBuilder name = new StringBuilder();
        int offset = 12;
        while (offset < length) {
            int labelLength = data[offset] & 0xFF;
            if (labelLength == 0) return name.toString().toLowerCase(Locale.ROOT);
            if ((labelLength & 0xC0) != 0 || offset + 1 + labelLength > length) return null;
            if (name.length() > 0) name.append('.');
            name.append(new String(data, offset + 1, labelLength, StandardCharsets.UTF_8));
            offset += 1 + labelLength;
        }
        return null;
    }

    private static int nameWireLength(byte[] data, int length) {
        int offset = 12;
        while (offset < length) {
            int labelLength = data[offset] & 0xFF;
            offset += 1 + labelLength;
            if (labelLength == 0) break;
        }
        return offset - 12;
    }

    private static byte[] parseIpv4(String ipv4) {
        if (ipv4 == null) return null;
        try {
            InetAddress address = InetAddress.getByName(ipv4.trim());
            if (!(address instanceof Inet4Address)) return null;
            return address.getAddress();
        } catch (Exception invalid) {
            return null;
        }
    }
}
