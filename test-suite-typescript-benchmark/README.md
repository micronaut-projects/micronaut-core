# Spike S5: TypeScript on Micronaut against Java, on HttpArena's profiles

The question of spike S5 of the TypeScript study: does a route written in TypeScript come within 25% of the same
route in Java, on the same Micronaut server, on HttpArena's baseline and JSON profiles, on Linux benchmark hardware
with 32 or more event loops?

This project is one Micronaut application with two controllers of the same routes:

- `JavaBenchmarkController`, the routes as HttpArena's `micronaut-production` entry writes them;
- `TsBenchmarkController` in `src/main/typescript/httparena/ts/routes.ts`, the same contract in TypeScript.

`-Dbench.lang=java` (the default) or `-Dbench.lang=typescript` picks one. The routes:

- `GET /baseline11?a=13&b=42` → `55`, and `POST` with a body of `20`, with a Content-Length or chunked → `75`,
  `text/plain`;
- `GET /json/{count}?m={multiplier}` → `{"items":[...],"count":N}`, each item of the dataset with its
  `total` = price × quantity × multiplier, `application/json`.

`requests/` holds HttpArena's request files and `src/main/resources/dataset.json` its dataset, copied from
github.com/MDA2AV/HttpArena (MIT licence) on 21 November 2026. The baseline profile rotates `get.raw`,
`post_cl.raw` and `post_chunked.raw` over every connection, as HttpArena does; the JSON profile sends `json-get.raw`,
`GET /json/50?m=1`.

## Build

```bash
./gradlew :test-suite-typescript-benchmark:installDist -Pmicronaut.typescript.tsc=<path to tsc>
```

`<path to tsc>` is the `lib/tsc` of the npm package `@typescript/typescript-<os>-<cpu>` at the version `.github/typescript/package.json` pins, as for
`test-suite-typescript`. Run it on a GraalVM JDK: GraalJS compiles JavaScript only with the Graal compiler.

## Run

```bash
test-suite-typescript-benchmark/s5.sh validate
test-suite-typescript-benchmark/s5.sh run --loops 1,8,32,64 --conns 4096
```

`validate` starts each server, checks every response against HttpArena's contract, checks that the server that
answers is the one of the language asked for, and compares the `/json/50` bodies of the two. `run` starts the server
of each language for each loop count, runs each profile with a warm-up round and then measured rounds, keeps the
best round as HttpArena does, and prints TypeScript as a share of Java. Results go to `build/s5/results.tsv`, with
the setup in `setup.txt`, the server logs and a GC log of each run.

`wrk` stands in for HttpArena's gcannon, which needs io_uring. With `--load-cpus` and `--server-cpus` the two are
pinned with `taskset`; HttpArena pins the server to 64 threads, `--server-cpus 0-31,64-95` on its host, and the
load generator to the rest.

On Linux benchmark hardware, for S5:

```bash
test-suite-typescript-benchmark/s5.sh run --loops 1,8,32,64 --conns 4096 --threads 32 \
    --server-cpus 0-31,64-95 --load-cpus 32-63,96-127 --duration 15s --warmup 30s --rounds 3
```

`S5_JAVA_OPTS` passes more options to the server's JVM, such as a heap size.

## Two routes that are experiments

The TypeScript controller has two routes that are not part of HttpArena's contract, to measure where the JSON
profile's time goes. Both answer the same body as `/json/{count}`:

- `/json-stringify/{count}` serializes the response with JavaScript's `JSON.stringify` and hands Java the string;
- `/json-java/{count}` builds the response in TypeScript as HttpArena's Java records, which serde writes without a
  conversion.

## Provisional results, on a Mac (21 November 2026)

Not S5's answer: an Apple M2 Max with 12 cores, wrk on the same machine with 4 threads and 256 connections, three
10-second rounds after 20 seconds of warm-up, Oracle GraalVM 25.0.4.

| Profile | Loops | Java | TypeScript | TypeScript / Java |
| --- | ---: | ---: | ---: | ---: |
| baseline | 1 | 82,934 | 99,339 | 120% |
| baseline | 4 | 99,785 | 99,950 | 100% (wrk is the limit) |
| json | 1 | 43,800 | 12,393 | 28% |
| json | 4 | 90,313 | 48,543 | 54% |

On one loop, the JSON route in TypeScript spent 75% of the loop's time converting its response into the Java copy
that serde writes, one call into the JavaScript context for each field, and 22% serializing. `JSON.stringify` gave
about 15,500 requests a second, with 90% of the time in GraalJS's own `stringify`; building the Java records from
TypeScript gave about 25,000, 57% of Java.

With D39, where JavaScript makes the Java copy of the response (same machine and settings, 21 November 2026):

| Profile | Loops | Java | TypeScript | TypeScript / Java |
| --- | ---: | ---: | ---: | ---: |
| baseline | 1 | 101,890 | 100,932 | 99% |
| baseline | 4 | 100,326 | 99,233 | 99% |
| json | 1 | 43,683 | 17,549 | 40% |
| json | 4 | 90,476 | 68,529 | 76% |

The 82,934 of Java on one loop in the first round was not seen again: 101,890 here, where the two are level.

Two variants were measured and left out: copying the nested data in JavaScript too, adding each element to a Java
list (39% and 72%), and handing the lists to Java as whole arrays (29% and 64%). A call from JavaScript into Java
with a value of JavaScript checks every target type mapping the run time registers with the engine, and that cost
more than the one call back into JavaScript that the converter of a nested object makes.

With BL132 fixed as well, the mappings that target `Object` merged into one (same machine and settings):

| Profile | Loops | Java | TypeScript | TypeScript / Java |
| --- | ---: | ---: | ---: | ---: |
| baseline | 1 | 107,179 | 101,605 | 95% |
| baseline | 4 | 100,031 | 99,466 | 99% |
| json | 1 | 45,189 | 18,607 | 41% |
| json | 4 | 90,325 | 74,973 | 83% |

On one loop the JSON route of TypeScript now spends 44% of its time in serde, about what Java's route spends there
(86% of a shorter request), 36% in the copy, and 4% in the predicates of mappings, where they took about half before.

And with the nested data copied in JavaScript too, which was slower before BL132 and is now a little faster:

| Profile | Loops | Java | TypeScript | TypeScript / Java |
| --- | ---: | ---: | ---: | ---: |
| json | 1 | 44,854 | 19,078 | 43% |
| json | 4 | 90,508 | 76,974 | 85% |

## Where the JSON route's time went, and what was done about it (27 November 2026)

Profiled with async-profiler on a running server and with the JMH benchmark `benchmarks-typescript`, which runs
one exchange through the server's pipeline on the server's event loop with no socket. On one loop a request to the
JSON route took 25.0 µs in Java and 53.7 µs in TypeScript: the sockets (7 µs), the serializing (13.5 and 14.3 µs)
and the HTTP server (4 µs) cost the same in both, the route's own TypeScript 1.2 µs, and the copy of the response
into Java objects 26.5 µs, over half of which was the engine asking the run time's type mappings about each value
handed to `List.add`.

| Exchange in JMH, µs | |
| --- | ---: |
| Java | 12.6 |
| TypeScript before | 26.2 |
| TypeScript with lists made without `List.add`, generated serializers, and one call into Java for an object and what it holds | 19.5 |
| `/json-flat`: one call for an item, written by hand, which is what the generated copy can come down to | 16.9 |
| `/json-bytes`: the JSON written as bytes by functions of TypeScript | 21.7 |
| `/json-java`: Java records made by TypeScript | 24.3 |
| `/json-written`, `/json-joined`: the JSON built as text in TypeScript | 37 |
| `/json-stringify`: `JSON.stringify` | 49 |

On the server that is 32,821 requests a second on one loop where it was 19,060, with Java at 43,219.

What is left is the call from JavaScript into Java, about 50 ns each and one for an item, the JavaScript of the copy
functions, which check what they read, and the route. Writing the JSON in JavaScript is no way round it: GraalJS
builds strings slowly, and a loop that writes bytes runs at about half the speed of Jackson.

```bash
./gradlew :benchmarks-typescript:jmhJar -Pmicronaut.typescript.tsc=<tsc>
java -jar benchmarks-typescript/build/libs/benchmarks-typescript-*-jmh.jar JsonRouteBenchmark -p lang=java,typescript -p route=JSON
```

`-p route=JSON_FLAT,JSON_FLAT_SERDE,JSON_FLAT_DIRECT,JSON_BYTES,JSON_JAVA,JSON_WRITTEN,JSON_JOINED,JSON_STRINGIFY` with `-p lang=typescript` runs the
experiments, and `-prof "async:libPath=<libasyncProfiler>;output=collapsed;event=cpu;threads=true"` profiles a run.

## Direct-to-Serde and direct-to-JSON-bytes exploration (30 November 2026)

Further JMH experiments on Oracle GraalVM 25.0.4.1.1 (`-wi 3 -i 3 -w 1s -r 1s -f 1 -prof gc`) explored reducing the
remaining gap between TypeScript `/json/50` and Java `/json/50`:

| Route | Implementation | Avg time (µs) | Alloc (B/op) |
| --- | --- | ---: | ---: |
| `java / JSON` | Java records + Micronaut Serde | 12.69 | 7,479 |
| `typescript / JSON` | Generated `flatMany` batch copy (hoisted prototypes, unrolled short string lists, `void` `micronautInto`) + Micronaut Serde | 19.14 | 32,221 |
| `typescript / JSON_FLAT` | Hand-written 50-call flat DTO builder (`FlatItems`) + Micronaut Serde | 16.13 | 31,156 |
| `typescript / JSON_FLAT_SERDE` | Hand-written 50-call columnar Java arrays (`FlatSerdeItems`) + direct-to-Serde `Serializer` (zero intermediate DTOs) | 14.15 | 28,619 |
| `typescript / JSON_FLAT_DIRECT` | Hand-written 50-call flat transfer writing UTF-8 JSON bytes directly in Java (`FlatJsonBytes`, zero DTOs, single pass) | 9.29 | 43,791 |

Two findings from these experiments:

1. **Packed `ByteBuffer` + concatenated strings regressed.** Packing numbers into a Java `ByteBuffer` via GraalJS
   `Float64Array`/`Int32Array` foreign buffer views and concatenating strings with `strs.join("")` + `String.substring`
   regressed `/json/50` to 24.18 µs (37.3 KB/op) when reconstructing DTOs and only reached 18.45 µs (33.2 KB/op) even
   with a zero-DTO direct-to-Serde serializer. Passing JS strings directly as typed Java `String` parameters avoids
   foreign typed-array write slow paths and extra string allocations.
2. **Bypassing intermediate DTOs and/or the second Serde pass closes or beats Java.** Streaming flat calls directly into
   columnar Java arrays for a direct-to-Serde `Serializer` (`JSON_FLAT_SERDE`) reaches **14.15 µs** (~89% of Java's
   throughput). Writing UTF-8 JSON bytes directly in Java during each flat call (`JSON_FLAT_DIRECT`) reaches **9.29 µs**
   (27% faster than Java's 12.69 µs), demonstrating that compiler-generated direct-to-`Encoder` or direct-to-UTF-8-JSON
   paths for `@Serdeable` TypeScript controller responses can match or surpass Java.
