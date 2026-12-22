package io.jmjlabs.memcachedcli.demo;

import io.jmjlabs.memcachedcli.ClientException;
import io.jmjlabs.memcachedcli.ClusterClient;
import io.jmjlabs.memcachedcli.KetamaRing;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class DemoEngine {
    private record MiniEntry(long flags, String val, long cas) {}

    private final List<String> nodes = List.of("cache-01:11211", "cache-02:11211", "cache-03:11211");
    private final boolean[] nodeDown = {false, false, false};
    private final Map<String, Map<String, MiniEntry>> nodeStores = new LinkedHashMap<>();
    private long casCounter = 1L;

    public DemoEngine() {
        resetCluster();
    }

    private void resetCluster() {
        nodeStores.clear();
        for (int i = 0; i < nodes.size(); i++) {
            nodeDown[i] = false;
            nodeStores.put(nodes.get(i), new LinkedHashMap<>());
        }
        casCounter = 1L;
    }

    public String dispatchJson(String requestJson) {
        String script = extractJsonString(requestJson, "script", "set user:101 \"Jinto Josan\"\ngets user:101");
        String toggleStr = extractJsonString(requestJson, "toggle_node", "-1");
        boolean failover = !"false".equalsIgnoreCase(extractJsonString(requestJson, "failover", "true"));
        boolean reset = "true".equalsIgnoreCase(extractJsonString(requestJson, "reset", "false"));

        if (reset) {
            resetCluster();
        }
        try {
            int tIdx = Integer.parseInt(toggleStr.trim());
            if (tIdx >= 0 && tIdx < nodeDown.length) {
                nodeDown[tIdx] = !nodeDown[tIdx];
            }
        } catch (RuntimeException ignored) {
            // no toggle
        }

        KetamaRing ring3 = new KetamaRing(nodes);
        KetamaRing ring2 = new KetamaRing(List.of("cache-01:11211", "cache-02:11211"));
        int moved = 0;
        for (int k = 0; k < 300; k++) {
            String probe = "key-" + k;
            if (!ring3.route(probe).equals(ring2.route(probe))) {
                moved++;
            }
        }
        double remapPct = Math.round((moved / 300.0) * 1000.0) / 10.0;

        ClusterClient cli = new ClusterClient(ring3, this::virtualExchange, failover);
        StringBuilder out = new StringBuilder();

        try {
            for (String raw : script.replace("\r\n", "\n").split("\n")) {
                String trimmed = raw.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                    continue;
                }
                out.append("mc-cli> ").append(trimmed).append('\n')
                        .append(cli.executeCliLine(trimmed)).append("\n\n");
            }
        } catch (ClientException ex) {
            out.append("ClientException: ").append(ex.getMessage()).append('\n');
        }

        StringBuilder nodesJson = new StringBuilder("[");
        for (int i = 0; i < nodes.size(); i++) {
            if (i > 0) {
                nodesJson.append(',');
            }
            String addr = nodes.get(i);
            nodesJson.append("{\"node\":");
            appendJsonString(addr, nodesJson);
            nodesJson.append(",\"down\":").append(nodeDown[i]);
            nodesJson.append(",\"keys\":").append(nodeStores.get(addr).size());
            nodesJson.append('}');
        }
        nodesJson.append(']');

        StringBuilder resp = new StringBuilder();
        resp.append("{\"ok\":true");
        resp.append(",\"continuum_points\":").append(ring3.continuumSize());
        resp.append(",\"remap_pct\":").append(remapPct);
        resp.append(",\"output\":");
        appendJsonString(out.toString().trim(), resp);
        resp.append(",\"nodes\":").append(nodesJson);
        resp.append("}");
        return resp.toString();
    }

    private String virtualExchange(String nodeAddr, byte[] wireReq) {
        int idx = nodes.indexOf(nodeAddr);
        if (idx >= 0 && nodeDown[idx]) {
            throw new ClientException("connection refused on " + nodeAddr);
        }
        Map<String, MiniEntry> map = nodeStores.get(nodeAddr);
        String raw = new String(wireReq, StandardCharsets.UTF_8);
        int eol = raw.indexOf("\r\n");
        String firstLine = eol >= 0 ? raw.substring(0, eol) : raw.trim();
        String[] p = firstLine.split("\\s+");
        String verb = p[0];

        return switch (verb) {
            case "set", "add", "replace" -> {
                String k = p[1];
                long flags = Long.parseLong(p[2]);
                String val = raw.substring(eol + 2, raw.length() - 2);
                if ("add".equals(verb) && map.containsKey(k)) {
                    yield "NOT_STORED\r\n";
                }
                if ("replace".equals(verb) && !map.containsKey(k)) {
                    yield "NOT_STORED\r\n";
                }
                map.put(k, new MiniEntry(flags, val, casCounter++));
                yield "STORED\r\n";
            }
            case "cas" -> {
                String k = p[1];
                long flags = Long.parseLong(p[2]);
                long wantCas = Long.parseLong(p[5]);
                String val = raw.substring(eol + 2, raw.length() - 2);
                MiniEntry cur = map.get(k);
                if (cur == null) {
                    yield "NOT_FOUND\r\n";
                }
                if (cur.cas() != wantCas) {
                    yield "EXISTS\r\n";
                }
                map.put(k, new MiniEntry(flags, val, casCounter++));
                yield "STORED\r\n";
            }
            case "get", "gets" -> {
                boolean withCas = "gets".equals(verb);
                StringBuilder sb = new StringBuilder();
                for (int i = 1; i < p.length; i++) {
                    MiniEntry e = map.get(p[i]);
                    if (e != null) {
                        int bLen = e.val().getBytes(StandardCharsets.UTF_8).length;
                        sb.append("VALUE ").append(p[i]).append(' ').append(e.flags()).append(' ').append(bLen);
                        if (withCas) {
                            sb.append(' ').append(e.cas());
                        }
                        sb.append("\r\n").append(e.val()).append("\r\n");
                    }
                }
                sb.append("END\r\n");
                yield sb.toString();
            }
            case "delete" -> map.remove(p[1]) != null ? "DELETED\r\n" : "NOT_FOUND\r\n";
            case "incr", "decr" -> {
                MiniEntry cur = map.get(p[1]);
                if (cur == null) {
                    yield "NOT_FOUND\r\n";
                }
                long v = Long.parseLong(cur.val().trim());
                long d = Long.parseLong(p[2]);
                long nxt = "incr".equals(verb) ? (v + d) : Math.max(0L, v - d);
                map.put(p[1], new MiniEntry(cur.flags(), Long.toString(nxt), casCounter++));
                yield nxt + "\r\n";
            }
            case "stats" -> "STAT curr_items " + map.size() + "\r\nEND\r\n";
            default -> "ERROR\r\n";
        };
    }

    public static String runCliDemo() {
        DemoEngine eng = new DemoEngine();
        String script = "set session:alpha \"kochi-edge\"\n"
                + "set session:beta \"mumbai-core\"\n"
                + "set session:gamma \"chennai-pop\"\n"
                + "set session:delta \"bengaluru-az\"\n"
                + "gets session:alpha session:beta session:gamma session:delta\n"
                + "route session:alpha";

        StringBuilder out = new StringBuilder();
        out.append("=== db-memcached-cli RFC 1321 MD5 Ketama Ring & Scatter-Gather Client ===\n\n");
        ClusterClient cli = new ClusterClient(new KetamaRing(eng.nodes), eng::virtualExchange, true);
        for (String ln : script.split("\n")) {
            out.append("mc-cli> ").append(ln).append("\n").append(cli.executeCliLine(ln)).append("\n\n");
        }
        return out.toString();
    }

    private static String extractJsonString(String json, String key, String fallback) {
        if (json == null) {
            return fallback;
        }
        String needle = "\"" + key + "\"";
        int kPos = json.indexOf(needle);
        if (kPos < 0) {
            return fallback;
        }
        int colon = json.indexOf(':', kPos + needle.length());
        if (colon < 0) {
            return fallback;
        }
        int i = colon + 1;
        while (i < json.length() && Character.isWhitespace(json.charAt(i))) {
            i++;
        }
        if (i >= json.length() || json.charAt(i) != '"') {
            return fallback;
        }
        i++;
        StringBuilder sb = new StringBuilder();
        while (i < json.length()) {
            char c = json.charAt(i++);
            if (c == '"') {
                return sb.toString();
            }
            if (c == '\\' && i < json.length()) {
                char esc = json.charAt(i++);
                switch (esc) {
                    case 'n' -> sb.append('\n');
                    case 'r' -> sb.append('\r');
                    case 't' -> sb.append('\t');
                    case '"' -> sb.append('"');
                    case '\\' -> sb.append('\\');
                    default -> sb.append(esc);
                }
            } else {
                sb.append(c);
            }
        }
        return fallback;
    }

    private static void appendJsonString(String s, StringBuilder sb) {
        sb.append('"');
        if (s != null) {
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                switch (c) {
                    case '"' -> sb.append("\\\"");
                    case '\\' -> sb.append("\\\\");
                    case '\n' -> sb.append("\\n");
                    case '\r' -> sb.append("\\r");
                    case '\t' -> sb.append("\\t");
                    default -> sb.append(c);
                }
            }
        }
        sb.append('"');
    }
}
