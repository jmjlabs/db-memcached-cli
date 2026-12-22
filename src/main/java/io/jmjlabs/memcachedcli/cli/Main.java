package io.jmjlabs.memcachedcli.cli;

import io.jmjlabs.memcachedcli.ClientException;
import io.jmjlabs.memcachedcli.ClusterClient;
import io.jmjlabs.memcachedcli.KetamaRing;
import io.jmjlabs.memcachedcli.demo.DemoEngine;
import io.jmjlabs.memcachedcli.net.TcpTransport;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public final class Main {
    private Main() {}

    public static void main(String[] args) {
        String serversCsv = "127.0.0.1:11211";
        int timeoutMs = 3000;
        boolean failover = true;
        List<String> cmdTokens = new ArrayList<>();

        for (int i = 0; i < args.length; i++) {
            String a = args[i];
            switch (a) {
                case "--demo", "-demo" -> {
                    System.out.print(DemoEngine.runCliDemo());
                    return;
                }
                case "-s", "--servers" -> serversCsv = args[++i];
                case "-t", "--timeout-ms" -> timeoutMs = Integer.parseInt(args[++i]);
                case "--no-failover" -> failover = false;
                default -> {
                    if (a.startsWith("-") && cmdTokens.isEmpty()) {
                        System.err.println("db-memcached-cli: unknown option " + a);
                        System.exit(2);
                    }
                    cmdTokens.add(a);
                }
            }
        }

        KetamaRing ring = new KetamaRing(Arrays.asList(serversCsv.split(",")));
        ClusterClient client = new ClusterClient(ring, new TcpTransport(timeoutMs), failover);

        if (!cmdTokens.isEmpty()) {
            try {
                System.out.println(client.executeCliLine(formatQuotedTokens(cmdTokens)));
            } catch (ClientException ex) {
                System.err.println("db-memcached-cli: " + ex.getMessage());
                System.exit(1);
            }
            return;
        }

        try (BufferedReader br = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
            while (true) {
                System.out.print("memcached-cluster> ");
                String line = br.readLine();
                if (line == null || "quit".equalsIgnoreCase(line.trim()) || "exit".equalsIgnoreCase(line.trim())) {
                    break;
                }
                if (line.trim().isEmpty()) {
                    continue;
                }
                try {
                    System.out.println(client.executeCliLine(line));
                } catch (ClientException ex) {
                    System.err.println("Error: " + ex.getMessage());
                }
            }
        } catch (IOException ex) {
            System.err.println("I/O error: " + ex.getMessage());
            System.exit(2);
        }
    }

    private static String formatQuotedTokens(List<String> toks) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < toks.size(); i++) {
            if (i > 0) {
                sb.append(' ');
            }
            String t = toks.get(i);
            if (t.contains(" ")) {
                sb.append('"').append(t.replace("\"", "\\\"")).append('"');
            } else {
                sb.append(t);
            }
        }
        return sb.toString();
    }
}
