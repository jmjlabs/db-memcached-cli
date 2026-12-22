package io.jmjlabs.memcachedcli;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.jmjlabs.memcachedcli.demo.DemoEngine;
import io.jmjlabs.memcachedcli.net.TcpTransport;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.Test;

class ClusterClientTest {

    @Test
    void verifiesRfc1321Md5AndKetamaMinimalKeyDisruption() {
        // RFC 1321 official test vector: MD5("abc") = 900150983cd24fb0d6963f7d28e17f72
        byte[] d = Md5.digest("abc".getBytes(StandardCharsets.US_ASCII));
        assertEquals(0x90, d[0] & 0xFF);
        assertEquals(0x01, d[1] & 0xFF);
        assertEquals(0x50, d[2] & 0xFF);
        assertEquals(0x72, d[15] & 0xFF);

        KetamaRing r4 = new KetamaRing(List.of("n1:11211", "n2:11211", "n3:11211", "n4:11211"));
        KetamaRing r3 = new KetamaRing(List.of("n1:11211", "n2:11211", "n3:11211"));

        int moved = 0;
        for (int i = 0; i < 1000; i++) {
            String k = "tenant:item:" + i;
            if (!r4.route(k).equals(r3.route(k))) {
                moved++;
            }
        }
        // Removing 1 of 4 nodes should remap roughly ~25% of keys (between 15% and 36%) instead of ~75% modulo!
        assertTrue(moved >= 150 && moved <= 360, "Expected ~25% Ketama remapping, got " + moved + "/1000");
    }

    @Test
    void scattersAndGathersMultiGetAcrossLiveTcpClusterNodes() throws Exception {
        try (MiniTcpNode nodeA = new MiniTcpNode(); MiniTcpNode nodeB = new MiniTcpNode()) {
            KetamaRing ring = new KetamaRing(List.of(nodeA.addr(), nodeB.addr()));
            ClusterClient cli = new ClusterClient(ring, new TcpTransport(2000), true);

            for (int i = 0; i < 12; i++) {
                cli.store("set", "k" + i, i, 0, "val-" + i, null);
            }
            assertTrue(!nodeA.map.isEmpty() && !nodeB.map.isEmpty(), "Both cluster nodes should receive keys");

            List<ClusterClient.RetrievedItem> items = cli.getMulti(List.of("k0", "k5", "k11", "missing"), true);
            assertEquals(3, items.size());
            assertEquals("val-5", items.get(1).value());
        }
    }

    @Test
    void demoEngineHandlesClusterFailover() {
        DemoEngine eng = new DemoEngine();
        String json = eng.dispatchJson("{\"script\":\"set k1 v1\\nset k2 v2\\ngets k1 k2\",\"toggle_node\":\"0\",\"failover\":\"true\"}");
        assertTrue(json.contains("\"ok\":true"));
        assertTrue(DemoEngine.runCliDemo().contains("md5_ketama=0x"));
    }

    private static final class MiniTcpNode implements AutoCloseable {
        final ServerSocket ss;
        final Map<String, String> map = new ConcurrentHashMap<>();
        final Thread acceptThread;

        MiniTcpNode() throws Exception {
            ss = new ServerSocket();
            ss.bind(new InetSocketAddress("127.0.0.1", 0));
            acceptThread = Thread.ofVirtual().start(() -> {
                while (!ss.isClosed()) {
                    try (Socket s = ss.accept();
                            BufferedReader br = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
                            OutputStream out = s.getOutputStream()) {
                        String hdr = br.readLine();
                        if (hdr == null) {
                            continue;
                        }
                        String[] p = hdr.split("\\s+");
                        if ("set".equals(p[0])) {
                            String val = br.readLine();
                            map.put(p[1], val);
                            out.write("STORED\r\n".getBytes(StandardCharsets.UTF_8));
                        } else if ("get".equals(p[0]) || "gets".equals(p[0])) {
                            StringBuilder sb = new StringBuilder();
                            for (int i = 1; i < p.length; i++) {
                                String v = map.get(p[i]);
                                if (v != null) {
                                    sb.append("VALUE ").append(p[i]).append(" 0 ").append(v.length())
                                            .append("gets".equals(p[0]) ? " 1" : "").append("\r\n")
                                            .append(v).append("\r\n");
                                }
                            }
                            sb.append("END\r\n");
                            out.write(sb.toString().getBytes(StandardCharsets.UTF_8));
                        }
                        out.flush();
                    } catch (Exception ignored) {
                        // closed
                    }
                }
            });
        }

        String addr() {
            return "127.0.0.1:" + ss.getLocalPort();
        }

        @Override
        public void close() throws Exception {
            ss.close();
        }
    }
}
