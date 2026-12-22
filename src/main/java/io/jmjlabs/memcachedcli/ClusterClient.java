package io.jmjlabs.memcachedcli;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class ClusterClient {

    public interface Transport {
        String exchange(String nodeAddr, byte[] wireRequest);
    }

    public record RetrievedItem(String node, String key, long flags, String value, Long casToken) {}

    public record CommandTrace(String command, String routedNode, long keyHash, String wireResponse) {}

    private final KetamaRing ring;
    private final Transport transport;
    private final boolean failoverOnError;

    public ClusterClient(KetamaRing ring, Transport transport, boolean failoverOnError) {
        this.ring = ring;
        this.transport = transport;
        this.failoverOnError = failoverOnError;
    }

    public KetamaRing ring() {
        return ring;
    }

    public CommandTrace store(String verb, String key, long flags, long exptime, String value, Long casUnique) {
        byte[] valBytes = value.getBytes(StandardCharsets.UTF_8);
        StringBuilder hdr = new StringBuilder(verb.toLowerCase(Locale.ROOT))
                .append(' ').append(key)
                .append(' ').append(flags)
                .append(' ').append(exptime)
                .append(' ').append(valBytes.length);
        if ("cas".equalsIgnoreCase(verb)) {
            if (casUnique == null) {
                throw new ClientException("cas command requires a CAS token");
            }
            hdr.append(' ').append(casUnique);
        }
        hdr.append("\r\n");

        byte[] hdrBytes = hdr.toString().getBytes(StandardCharsets.UTF_8);
        byte[] frame = new byte[hdrBytes.length + valBytes.length + 2];
        System.arraycopy(hdrBytes, 0, frame, 0, hdrBytes.length);
        System.arraycopy(valBytes, 0, frame, hdrBytes.length, valBytes.length);
        frame[frame.length - 2] = '\r';
        frame[frame.length - 1] = '\n';

        return sendKeyRouted(verb + " " + key, key, frame);
    }

    public List<RetrievedItem> getMulti(List<String> keys, boolean withCas) {
        Map<String, List<String>> grouped = new LinkedHashMap<>();
        for (String k : keys) {
            String primary = ring.route(k);
            grouped.computeIfAbsent(primary, ignored -> new ArrayList<>()).add(k);
        }

        Map<String, RetrievedItem> found = new LinkedHashMap<>();
        String verb = withCas ? "gets" : "get";

        for (var entry : grouped.entrySet()) {
            String node = entry.getKey();
            List<String> nodeKeys = entry.getValue();
            String req = verb + " " + String.join(" ", nodeKeys) + "\r\n";
            try {
                String rawResp = transport.exchange(node, req.getBytes(StandardCharsets.UTF_8));
                parseValueBlocks(node, rawResp, found);
            } catch (ClientException ex) {
                if (!failoverOnError || ring.servers().size() <= 1) {
                    throw ex;
                }
                for (String k : nodeKeys) {
                    List<String> candidates = ring.routeCandidates(k);
                    for (int i = 1; i < candidates.size(); i++) {
                        try {
                            String singleReq = verb + " " + k + "\r\n";
                            String fbResp = transport.exchange(candidates.get(i), singleReq.getBytes(StandardCharsets.UTF_8));
                            parseValueBlocks(candidates.get(i), fbResp, found);
                            break;
                        } catch (ClientException ignored) {
                            // try next candidate on continuum
                        }
                    }
                }
            }
        }

        List<RetrievedItem> ordered = new ArrayList<>();
        for (String k : keys) {
            RetrievedItem hit = found.get(k);
            if (hit != null) {
                ordered.add(hit);
            }
        }
        return ordered;
    }

    public CommandTrace delete(String key) {
        byte[] frame = ("delete " + key + "\r\n").getBytes(StandardCharsets.UTF_8);
        return sendKeyRouted("delete " + key, key, frame);
    }

    public CommandTrace counter(boolean incr, String key, long delta) {
        String verb = incr ? "incr" : "decr";
        byte[] frame = (verb + " " + key + " " + toUnsignedString(delta) + "\r\n").getBytes(StandardCharsets.UTF_8);
        return sendKeyRouted(verb + " " + key, key, frame);
    }

    public Map<String, String> clusterStats() {
        Map<String, String> out = new LinkedHashMap<>();
        byte[] req = "stats\r\n".getBytes(StandardCharsets.UTF_8);
        for (String srv : ring.servers()) {
            try {
                out.put(srv, transport.exchange(srv, req).trim());
            } catch (ClientException ex) {
                out.put(srv, "UNREACHABLE (" + ex.getMessage() + ")");
            }
        }
        return out;
    }

    public String executeCliLine(String line) {
        List<String> toks = splitTokens(line);
        if (toks.isEmpty()) {
            return "";
        }
        String cmd = toks.get(0).toLowerCase(Locale.ROOT);
        return switch (cmd) {
            case "set", "add", "replace", "append", "prepend" -> {
                if (toks.size() == 3) {
                    CommandTrace ct = store(cmd, toks.get(1), 0, 0, toks.get(2), null);
                    yield "[" + ct.routedNode() + " @ 0x" + Long.toHexString(ct.keyHash()) + "] " + ct.wireResponse().trim();
                }
                if (toks.size() >= 5) {
                    long flags = Long.parseLong(toks.get(2));
                    long exp = Long.parseLong(toks.get(3));
                    CommandTrace ct = store(cmd, toks.get(1), flags, exp, toks.get(4), null);
                    yield "[" + ct.routedNode() + " @ 0x" + Long.toHexString(ct.keyHash()) + "] " + ct.wireResponse().trim();
                }
                throw new ClientException("usage: " + cmd + " <key> [<flags> <exptime>] <value>");
            }
            case "cas" -> {
                if (toks.size() != 6) {
                    throw new ClientException("usage: cas <key> <flags> <exptime> <cas_token> <value>");
                }
                CommandTrace ct = store("cas", toks.get(1), Long.parseLong(toks.get(2)), Long.parseLong(toks.get(3)), toks.get(5), parseUnsignedLong(toks.get(4)));
                yield "[" + ct.routedNode() + " @ 0x" + Long.toHexString(ct.keyHash()) + "] " + ct.wireResponse().trim();
            }
            case "get", "gets" -> {
                if (toks.size() < 2) {
                    throw new ClientException("usage: " + cmd + " <key1> [key2...]");
                }
                List<RetrievedItem> hits = getMulti(toks.subList(1, toks.size()), "gets".equals(cmd));
                if (hits.isEmpty()) {
                    yield "(miss / END)";
                }
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < hits.size(); i++) {
                    if (i > 0) {
                        sb.append('\n');
                    }
                    RetrievedItem it = hits.get(i);
                    sb.append('[').append(it.node()).append("] ").append(it.key())
                            .append(" (flags=").append(it.flags())
                            .append(it.casToken() != null ? ", cas=" + it.casToken() : "")
                            .append(") => \"").append(it.value()).append('"');
                }
                yield sb.toString();
            }
            case "delete", "del" -> {
                if (toks.size() != 2) {
                    throw new ClientException("usage: delete <key>");
                }
                CommandTrace ct = delete(toks.get(1));
                yield "[" + ct.routedNode() + "] " + ct.wireResponse().trim();
            }
            case "incr", "decr" -> {
                if (toks.size() < 2) {
                    throw new ClientException("usage: " + cmd + " <key> [delta]");
                }
                long delta = toks.size() >= 3 ? parseUnsignedLong(toks.get(2)) : 1L;
                CommandTrace ct = counter("incr".equals(cmd), toks.get(1), delta);
                yield "[" + ct.routedNode() + "] " + ct.wireResponse().trim();
            }
            case "route" -> {
                if (toks.size() != 2) {
                    throw new ClientException("usage: route <key>");
                }
                String key = toks.get(1);
                yield "key=" + key + " md5_ketama=0x" + Long.toHexString(ring.hashKey(key))
                        + " chain=" + String.join(" -> ", ring.routeCandidates(key));
            }
            case "stats" -> {
                StringBuilder sb = new StringBuilder();
                for (var kv : clusterStats().entrySet()) {
                    sb.append("=== ").append(kv.getKey()).append(" ===\n").append(kv.getValue()).append('\n');
                }
                yield sb.toString().trim();
            }
            default -> throw new ClientException("Unknown client command '" + cmd + "'");
        };
    }

    private CommandTrace sendKeyRouted(String label, String key, byte[] frame) {
        long hash = ring.hashKey(key);
        List<String> candidates = failoverOnError ? ring.routeCandidates(key) : List.of(ring.route(key));
        ClientException lastErr = null;
        for (String node : candidates) {
            try {
                String reply = transport.exchange(node, frame);
                return new CommandTrace(label, node, hash, reply);
            } catch (ClientException ex) {
                lastErr = ex;
            }
        }
        throw lastErr != null ? lastErr : new ClientException("No healthy cluster nodes");
    }

    private static void parseValueBlocks(String node, String raw, Map<String, RetrievedItem> out) {
        int pos = 0;
        while (pos < raw.length()) {
            int eol = raw.indexOf("\r\n", pos);
            if (eol < 0) {
                break;
            }
            String header = raw.substring(pos, eol).trim();
            pos = eol + 2;
            if ("END".equals(header) || header.isEmpty()) {
                break;
            }
            if (!header.startsWith("VALUE ")) {
                throw new ClientException("Unexpected Memcached retrieval header: " + header);
            }
            String[] parts = header.split("\\s+");
            String key = parts[1];
            long flags = parseUnsignedLong(parts[2]);
            int byteLen = Integer.parseInt(parts[3]);
            Long cas = parts.length >= 5 ? parseUnsignedLong(parts[4]) : null;

            // Slice exact UTF-8 byte count from remaining string
            byte[] remBytes = raw.substring(pos).getBytes(StandardCharsets.UTF_8);
            if (remBytes.length < byteLen + 2) {
                throw new ClientException("Truncated VALUE block from " + node);
            }
            String valStr = new String(remBytes, 0, byteLen, StandardCharsets.UTF_8);
            out.put(key, new RetrievedItem(node, key, flags, valStr, cas));
            pos += valStr.length() + 2;
        }
    }

    public static List<String> splitTokens(String line) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean active = false;
        char q = 0;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (q != 0) {
                if (c == '\\' && i + 1 < line.length()) {
                    cur.append(line.charAt(++i));
                } else if (c == q) {
                    q = 0;
                } else {
                    cur.append(c);
                }
                continue;
            }
            if (c == '"' || c == '\'') {
                q = c;
                active = true;
            } else if (Character.isWhitespace(c)) {
                if (active) {
                    out.add(cur.toString());
                    cur.setLength(0);
                    active = false;
                }
            } else {
                cur.append(c);
                active = true;
            }
        }
        if (q != 0) {
            throw new ClientException("Unclosed quote in command");
        }
        if (active) {
            out.add(cur.toString());
        }
        return out;
    }

    private static int compareUnsigned(long x, long y) {
        return Long.compare(x ^ Long.MIN_VALUE, y ^ Long.MIN_VALUE);
    }

    private static long parseUnsignedLong(String s) {
        if (s == null || s.isEmpty()) {
            throw new NumberFormatException("empty string");
        }
        int start = 0;
        if (s.charAt(0) == '+') {
            start = 1;
            if (start == s.length()) {
                throw new NumberFormatException(s);
            }
        }
        long val = 0L;
        for (int i = start; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') {
                throw new NumberFormatException(s);
            }
            int digit = c - '0';
            if (compareUnsigned(val, 1844674407370955161L) > 0
                    || (val == 1844674407370955161L && digit > 5)) {
                throw new NumberFormatException("overflow: " + s);
            }
            val = val * 10L + digit;
        }
        return val;
    }

    private static String toUnsignedString(long x) {
        if (x >= 0L) {
            return Long.toString(x);
        }
        long quotient = (x >>> 1) / 5L;
        long rem = x - quotient * 10L;
        return Long.toString(quotient) + Long.toString(rem);
    }
}
