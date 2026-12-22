package io.jmjlabs.memcachedcli.net;

import io.jmjlabs.memcachedcli.ClientException;
import io.jmjlabs.memcachedcli.ClusterClient;
import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

public final class TcpTransport implements ClusterClient.Transport {
    private final int timeoutMs;

    public TcpTransport(int timeoutMs) {
        this.timeoutMs = timeoutMs <= 0 ? 3000 : timeoutMs;
    }

    @Override
    public String exchange(String nodeAddr, byte[] wireRequest) {
        int colon = nodeAddr.lastIndexOf(':');
        String host = colon > 0 ? nodeAddr.substring(0, colon) : nodeAddr;
        int port = colon > 0 ? Integer.parseInt(nodeAddr.substring(colon + 1)) : 11211;

        String reqPreview = new String(wireRequest, StandardCharsets.UTF_8).trim().toLowerCase();
        boolean multiLineReply = reqPreview.startsWith("get ") || reqPreview.startsWith("gets ") || reqPreview.startsWith("stats");

        try (Socket sock = new Socket()) {
            sock.connect(new InetSocketAddress(host, port), timeoutMs);
            sock.setSoTimeout(timeoutMs);
            OutputStream out = sock.getOutputStream();
            BufferedInputStream in = new BufferedInputStream(sock.getInputStream(), 8192);
            out.write(wireRequest);
            out.flush();

            if (!multiLineReply) {
                return readCrlfLine(in) + "\r\n";
            }

            StringBuilder full = new StringBuilder();
            while (true) {
                String hdr = readCrlfLine(in);
                if (hdr == null) {
                    break;
                }
                full.append(hdr).append("\r\n");
                if ("END".equals(hdr) || hdr.startsWith("ERROR") || hdr.startsWith("CLIENT_ERROR") || hdr.startsWith("SERVER_ERROR")) {
                    break;
                }
                if (hdr.startsWith("VALUE ")) {
                    String[] p = hdr.split("\\s+");
                    int byteLen = Integer.parseInt(p[3]);
                    byte[] payload = in.readNBytes(byteLen + 2);
                    full.append(new String(payload, StandardCharsets.UTF_8));
                }
            }
            return full.toString();
        } catch (IOException ex) {
            throw new ClientException("node " + nodeAddr + " transport error: " + ex.getMessage());
        }
    }

    private static String readCrlfLine(BufferedInputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream(64);
        while (true) {
            int b = in.read();
            if (b == -1) {
                return bos.size() == 0 ? null : bos.toString(StandardCharsets.UTF_8);
            }
            if (b == '\n') {
                byte[] arr = bos.toByteArray();
                int len = (arr.length > 0 && arr[arr.length - 1] == '\r') ? arr.length - 1 : arr.length;
                return new String(arr, 0, len, StandardCharsets.UTF_8);
            }
            bos.write(b);
        }
    }
}
