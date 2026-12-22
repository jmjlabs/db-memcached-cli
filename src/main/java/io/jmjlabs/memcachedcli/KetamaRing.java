package io.jmjlabs.memcachedcli;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;

public final class KetamaRing {
    private static final int REPS_PER_SERVER = 40; // 40 MD5 digests * 4 slices = 160 Continuum points per node

    private final List<String> servers;
    private final TreeMap<Long, String> continuum = new TreeMap<>();

    public KetamaRing(List<String> serverList) {
        if (serverList == null || serverList.isEmpty()) {
            throw new ClientException("KetamaRing requires at least one server address");
        }
        Set<String> dedup = new LinkedHashSet<>();
        for (String s : serverList) {
            String trimmed = s.trim();
            if (!trimmed.isEmpty()) {
                dedup.add(trimmed);
            }
        }
        if (dedup.isEmpty()) {
            throw new ClientException("KetamaRing requires at least one non-empty server address");
        }
        this.servers = List.copyOf(dedup);
        for (String srv : this.servers) {
            for (int i = 0; i < REPS_PER_SERVER; i++) {
                byte[] digest = Md5.digest((srv + "-" + i).getBytes(StandardCharsets.UTF_8));
                for (int h = 0; h < 4; h++) {
                    long point = ketamaPoint(digest, h);
                    continuum.put(point, srv);
                }
            }
        }
    }

    public List<String> servers() {
        return servers;
    }

    public int continuumSize() {
        return continuum.size();
    }

    public long hashKey(String key) {
        byte[] digest = Md5.digest(key.getBytes(StandardCharsets.UTF_8));
        return ketamaPoint(digest, 0);
    }

    public String route(String key) {
        long h = hashKey(key);
        var entry = continuum.ceilingEntry(h);
        if (entry == null) {
            entry = continuum.firstEntry();
        }
        return entry.getValue();
    }

    // Returns ordered failover candidates starting from primary owner around the clockwise Ketama continuum.
    public List<String> routeCandidates(String key) {
        if (servers.size() == 1) {
            return servers;
        }
        long h = hashKey(key);
        List<String> ordered = new ArrayList<>(servers.size());
        var tail = continuum.tailMap(h, true).values();
        for (String srv : tail) {
            if (!ordered.contains(srv)) {
                ordered.add(srv);
                if (ordered.size() == servers.size()) {
                    return ordered;
                }
            }
        }
        for (String srv : continuum.values()) {
            if (!ordered.contains(srv)) {
                ordered.add(srv);
                if (ordered.size() == servers.size()) {
                    break;
                }
            }
        }
        return Collections.unmodifiableList(ordered);
    }

    private static long ketamaPoint(byte[] digest, int quad) {
        int off = quad * 4;
        return ((long) (digest[off + 3] & 0xFF) << 24)
                | ((long) (digest[off + 2] & 0xFF) << 16)
                | ((long) (digest[off + 1] & 0xFF) << 8)
                | ((long) (digest[off] & 0xFF));
    }
}
