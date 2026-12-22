# db-memcached-cli

Zero-dependency distributed Memcached ASCII client and interactive cluster REPL in Java 25 LTS implementing RFC 1321 MD5 Ketama consistent-hashing continuum routing (`160` virtual points per server), scatter-gather multi-key `get`/`gets` batching, clockwise continuum failover, and a TeaVM AOT browser playground.

## System Intention & Functional Specification

`db-memcached-cli` routes Memcached operations across a horizontally partitioned cluster of `:11211` cache nodes without server-side coordination:

- **RFC 1321 MD5 Ketama Consistent Hashing:** Places each configured `host:port` server at 160 virtual positions on a 32-bit unsigned ring continuum (40 MD5 digests $\times$ 4 little-endian 32-bit slices per digest, matching standard `libketama`), keeping key remapping close to $1/N$ when a node is added or removed.
- **Scatter-Gather Multi-Key Retrieval:** Partitions `get k1 k2 ... kM` and `gets k1 k2 ... kM` by target primary node, transmits one batched wire command per participating server, parses binary-safe `VALUE` blocks, and reassembles results in caller key order.
- **Clockwise Ring Failover & Diagnostic `route` Inspection:** Walks distinct clockwise continuum successors (`routeCandidates`) automatically on node transport failure (configurable via `--no-failover`) and exposes exact Ketama hash coordinates via `route <key>`.

## Architecture & Data Flow

```text
  REPL / CLI Invocation (--servers n1:11211,n2:11211,n3:11211)
                              |
                              v
 +----------------------------------------------------------+
 |                     db-memcached-cli                     |
 |                                                          |
 |  +----------------------+    +------------------------+  |
 |  | ClusterClient        |--->| KetamaRing (TreeMap)   |  |
 |  | - Scatter-Gather Get |    | - Pure RFC 1321 MD5    |  |
 |  | - CAS / Counter Wire |    | - 160 VNodes / Server  |  |
 |  +----------+-----------+    +-----------+------------+  |
 |             |                            |               |
 |             +-------------+--------------+               |
 |                           v                              |
 |             +----------------------------+               |
 |             | Transport Seam             |               |
 |             | - TcpTransport (:11211)    |               |
 |             | - Virtual Cluster (TeaVM)  |               |
 |             +----------------------------+               |
 +----------------------------------------------------------+
```

## Module Responsibilities

| Module / File | Responsibility |
| :--- | :--- |
| `ClientException.java` | Transport, syntax, and protocol framing diagnostic exception. |
| `Md5.java` | Pure-Java RFC 1321 128-bit MD5 implementation enabling reflection-free Ketama hashing on both JVM and TeaVM. |
| `KetamaRing.java` | 160-point-per-node consistent-hashing continuum (`TreeMap.ceilingEntry` + wrap-around `firstEntry`) and clockwise failover chain generator. |
| `ClusterClient.java` | Scatter-gather `getMulti`, `store` (`set`/`add`/`replace`/`append`/`prepend`/`cas`), `delete`, `incr`/`decr`, `route`, and `clusterStats`. |
| `net/TcpTransport.java` | Socket-timeout-bounded Memcached ASCII wire exchanger handling single-line and multi-block `VALUE ... END` frames. |
| `demo/DemoEngine.java` | Embedded 3-node virtual cluster with live node-outage injection shared by `--demo` and TeaVM. |
| `src/teavm/java/.../WebBridge.java` | TeaVM `@JSFunctor` bridge exporting `window.jmjDemoDispatch`. |
| `cli/Main.java` | CLI entrypoint supporting `-s`/`--servers`, `-t`/`--timeout-ms`, `--no-failover`, one-shot commands, interactive REPL, and `--demo`. |

## Design Decisions & Trade-offs

- **160 Virtual Nodes via 4x MD5 Unpacking (`libketama` Compatibility):** Computing 40 MD5 digests per server and extracting four 32-bit unsigned integers from each 16-byte digest yields 160 well-dispersed ring points at one-quarter the hashing cost of 160 separate hashes, matching standard cross-language Ketama ring layouts.
- **Per-Node Batching on Multi-Key `get`:** Issuing $G$ sequential network round-trips for a $G$-key `get` degrades tail latency linearly; grouping keys by `ring.route(key)` bounds network requests to at most $\min(G, N)$ server exchanges.

## Time & Space Complexity

*Note: Complexity reflects $N$ cluster servers ($160N$ continuum points) and a multi-key batch of $G$ keys.*

| Operation | Time Complexity | Space Complexity |
| :--- | :--- | :--- |
| Ketama Ring Construction | $O(N \log N)$ (`160N` insertions) | $O(N)$ (`160N` `TreeMap` entries) |
| Primary Key Routing (`route`) | $O(\log N)$ (`ceilingEntry`) | $O(1)$ |
| Scatter-Gather `getMulti` ($G$ keys) | $O(G \log N)$ routing + $\le N$ RPCs | $O(G)$ grouped request & result maps |

## Edge Cases Handled

- **Continuum Wrap-Around Past Largest Ring Point:** Keys whose 32-bit hash exceeds `continuum.lastKey()` (`ceilingEntry == null`) wrap cleanly to `continuum.firstEntry()` to complete the circle.
- **Duplicate Server Addresses in `--servers`:** Deduplicates repeated host:port entries via `LinkedHashSet` during ring initialization so ring weights remain balanced.
- **Partial Cluster Outage:** Marks unreachable nodes inline in `stats` output without aborting diagnostics for healthy peers.

## Usage & Verification Commands

```bash
# Compile with strict warnings, run JUnit 5 suite, and build executable JAR
make lint
make test
make build

# Run self-contained CLI Ketama routing & scatter-gather walkthrough
make demo

# Build static GitHub Pages TeaVM playground (./dist)
make build-pages

# Execute one-shot commands or launch interactive REPL across a cluster
java -jar target/db-memcached-cli.jar -s 127.0.0.1:11211,127.0.0.1:11212 route session:42
java -jar target/db-memcached-cli.jar -s 127.0.0.1:11211,127.0.0.1:11212
```

## Key Engineering Learnings

- **Consistent Hashing vs. Modulo `hash(k) % N`:** Removing 1 node from a 4-node modulo-routed cache invalidates roughly three-quarters of all keys simultaneously (causing an origin database stampede), whereas the 160-point Ketama ring remaps roughly one-quarter ($\approx 1/N$) of keys while leaving surviving node assignments untouched.
- **Pure-Java MD5 for AOT Targets:** Avoiding `MessageDigest.getInstance("MD5")` bypasses provider-lookup reflection overhead and compiles directly to typed integer bit-rotations in TeaVM.
