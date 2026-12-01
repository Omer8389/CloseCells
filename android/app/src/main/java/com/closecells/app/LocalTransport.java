package com.closecells.app;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.nio.charset.StandardCharsets;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.Set;

final class LocalTransport implements AutoCloseable {
    private static final int PORT = 41938;
    private static final int MAX_FRAME = 1200;

    interface Listener {
        void receive(String frame, InetSocketAddress source);
    }

    private final DatagramSocket socket;

    LocalTransport(Listener listener) throws SocketException {
        socket = new DatagramSocket(null);
        try {
            socket.setReuseAddress(true);
            socket.setBroadcast(true);
            socket.bind(new InetSocketAddress(PORT));
        } catch (SocketException error) {
            socket.close();
            throw error;
        }
        Thread worker = new Thread(() -> read(listener), "CloseCells Wi-Fi");
        worker.setDaemon(true);
        worker.start();
    }

    private void read(Listener listener) {
        while (!socket.isClosed()) {
            byte[] buffer = new byte[MAX_FRAME + 1];
            DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
            try {
                socket.receive(packet);
                if (packet.getLength() <= MAX_FRAME) {
                    listener.receive(new String(buffer, 0, packet.getLength(), StandardCharsets.US_ASCII),
                            new InetSocketAddress(packet.getAddress(), packet.getPort()));
                }
            } catch (IOException error) {
                close();
            }
        }
    }

    void broadcast(String frame) throws IOException {
        Set<InetAddress> destinations = new LinkedHashSet<>();
        destinations.add(InetAddress.getByName("255.255.255.255"));
        Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
        while (interfaces != null && interfaces.hasMoreElements()) {
            NetworkInterface network = interfaces.nextElement();
            if (!network.isUp() || network.isLoopback()) continue;
            for (InterfaceAddress address : network.getInterfaceAddresses()) {
                if (address.getBroadcast() != null) destinations.add(address.getBroadcast());
            }
        }

        IOException failure = null;
        boolean sent = false;
        for (InetAddress destination : destinations) {
            try {
                send(frame, new InetSocketAddress(destination, PORT));
                sent = true;
            } catch (IOException error) {
                failure = error;
            }
        }
        if (!sent && failure != null) throw failure;
    }

    void sendToPeer(String frame, String host) throws IOException {
        send(frame, new InetSocketAddress(InetAddress.getByName(host), PORT));
    }

    void send(String frame, InetSocketAddress address) throws IOException {
        byte[] bytes = frame.getBytes(StandardCharsets.US_ASCII);
        if (bytes.length > MAX_FRAME) throw new IOException("Mesaj çok uzun.");
        socket.send(new DatagramPacket(bytes, bytes.length, address));
    }

    boolean isClosed() { return socket.isClosed(); }

    @Override
    public void close() {
        socket.close();
    }
}
