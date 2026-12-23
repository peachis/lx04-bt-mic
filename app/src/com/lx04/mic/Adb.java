package com.lx04.mic;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/**
 * Minimal client for the speaker's own adbd. SP5.5 runs it as root on port 5555 without
 * authentication, which is the only way an ordinary app here can reach tinycap and iptables.
 */
final class Adb extends InputStream {
    private static final int CNXN = 0x4e584e43, OPEN = 0x4e45504f, OKAY = 0x59414b4f,
            WRTE = 0x45545257, CLSE = 0x45534c43;

    private final Socket socket = new Socket();
    private DataInputStream in;
    private OutputStream out;
    private int command, remote, at;
    private byte[] data = new byte[0];
    private boolean closed;

    Adb(String shell) throws IOException {
        try {
            socket.connect(new InetSocketAddress("127.0.0.1", 5555), 3000);
            socket.setSoTimeout(10000);
            in = new DataInputStream(socket.getInputStream());
            out = socket.getOutputStream();
            send(CNXN, 0x01000000, 4096, "host::\0".getBytes(StandardCharsets.UTF_8));
            receive();
            if (command != CNXN) throw new IOException("adbd refused the connection");
            send(OPEN, 1, 0, ("exec:" + shell + "\0").getBytes(StandardCharsets.UTF_8));
            receive();
            if (command != OKAY) throw new IOException("adbd refused the command");
        } catch (IOException e) {
            socket.close();
            throw e;
        }
    }

    static String run(String shell) throws IOException {
        try (Adb adb = new Adb(shell)) {
            ByteArrayOutputStream all = new ByteArrayOutputStream();
            byte[] b = new byte[1024];
            for (int n; (n = adb.read(b, 0, b.length)) > 0; ) all.write(b, 0, n);
            return all.toString("UTF-8").trim();
        }
    }

    @Override public int read() throws IOException {
        byte[] b = new byte[1];
        return read(b, 0, 1) < 0 ? -1 : b[0] & 255;
    }

    @Override public int read(byte[] b, int off, int len) throws IOException {
        while (at == data.length) {
            if (closed) return -1;
            receive();
            if (command == WRTE) send(OKAY, 1, remote, new byte[0]);
            else if (command == CLSE) closed = true;
        }
        int n = Math.min(len, data.length - at);
        System.arraycopy(data, at, b, off, n);
        at += n;
        return n;
    }

    @Override public void close() throws IOException {
        socket.close();
    }

    private void send(int cmd, int a, int b, byte[] body) throws IOException {
        int sum = 0;
        for (byte x : body) sum += x & 255;
        ByteBuffer m = ByteBuffer.allocate(24 + body.length).order(ByteOrder.LITTLE_ENDIAN);
        m.putInt(cmd).putInt(a).putInt(b).putInt(body.length).putInt(sum).putInt(~cmd).put(body);
        out.write(m.array());
        out.flush();
    }

    private void receive() throws IOException {
        byte[] head = new byte[24];
        in.readFully(head);
        ByteBuffer m = ByteBuffer.wrap(head).order(ByteOrder.LITTLE_ENDIAN);
        command = m.getInt();
        remote = m.getInt();
        m.getInt();
        int size = m.getInt();
        if (size < 0 || size > 1 << 20) throw new IOException("bad adb packet");
        byte[] body = new byte[size];
        in.readFully(body);
        data = command == WRTE ? body : new byte[0];
        at = 0;
    }
}
