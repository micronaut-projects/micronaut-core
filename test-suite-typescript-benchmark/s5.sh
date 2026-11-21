#!/usr/bin/env bash
# Spike S5: HttpArena's baseline and JSON profiles against the same Micronaut server, with the routes in Java and in
# TypeScript. See README.md.
#
#   s5.sh validate                       start each server and check its responses against HttpArena's contract
#   s5.sh run [options]                  measure, and print TypeScript as a share of Java
#
# Options of run (environment variables of the same name in capitals work too):
#   --profiles baseline,json   the profiles to run
#   --loops 1,4,8              event loop counts of the server, each a separate run
#   --conns 4096               connections of wrk (HttpArena: 4096 for both profiles)
#   --threads N                threads of wrk (default: half the cores)
#   --duration 15s             length of a measured round
#   --warmup 20s               length of the unmeasured round before them
#   --rounds 3                 measured rounds; the best is kept, as HttpArena does
#   --server-cpus LIST         taskset CPU list for the server (Linux), e.g. 0-31,64-95
#   --load-cpus LIST           taskset CPU list for wrk (Linux)
#   --out DIR                  where results and GC logs go (default build/s5)
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
APP="$HERE/build/install/test-suite-typescript-benchmark/bin/test-suite-typescript-benchmark"
PORT=8080
PROFILES="${PROFILES:-baseline,json}"
LOOPS="${LOOPS:-1,4,8}"
CONNS="${CONNS:-4096}"
CORES="$( (nproc 2>/dev/null || sysctl -n hw.ncpu) | head -1)"
THREADS="${THREADS:-$(( CORES > 1 ? CORES / 2 : 1 ))}"
DURATION="${DURATION:-15s}"
WARMUP="${WARMUP:-20s}"
ROUNDS="${ROUNDS:-3}"
SERVER_CPUS="${SERVER_CPUS:-}"
LOAD_CPUS="${LOAD_CPUS:-}"
OUT="${OUT:-$HERE/build/s5}"

usage() { sed -n '2,20p' "$0"; exit 1; }

command="${1:-}"; [ -n "$command" ] || usage; shift
while [ $# -gt 0 ]; do
    case "$1" in
        --profiles) PROFILES="$2"; shift 2 ;;
        --loops) LOOPS="$2"; shift 2 ;;
        --conns) CONNS="$2"; shift 2 ;;
        --threads) THREADS="$2"; shift 2 ;;
        --duration) DURATION="$2"; shift 2 ;;
        --warmup) WARMUP="$2"; shift 2 ;;
        --rounds) ROUNDS="$2"; shift 2 ;;
        --server-cpus) SERVER_CPUS="$2"; shift 2 ;;
        --load-cpus) LOAD_CPUS="$2"; shift 2 ;;
        --out) OUT="$2"; shift 2 ;;
        *) usage ;;
    esac
done

[ -x "$APP" ] || { echo "Build it first: ./gradlew :test-suite-typescript-benchmark:installDist -Pmicronaut.typescript.tsc=<tsc>" >&2; exit 1; }
command -v wrk >/dev/null || { echo "wrk is not on the PATH" >&2; exit 1; }
mkdir -p "$OUT"

pinned() { # pinned <cpus> <command...>: run under taskset where a CPU list is given and taskset exists
    local cpus="$1"; shift
    if [ -n "$cpus" ] && command -v taskset >/dev/null; then taskset -c "$cpus" "$@"; else "$@"; fi
}

serve() { # serve <cpus> <command...>: as pinned, but replacing the shell, so that $! is the server itself
    local cpus="$1"; shift
    if [ -n "$cpus" ] && command -v taskset >/dev/null; then exec taskset -c "$cpus" "$@"; else exec "$@"; fi
}

SERVER_PID=""
start_server() { # start_server <lang> <loops> <gc log>
    local lang="$1" loops="$2" gclog="$3"
    # a server left on the port would answer for this one
    if curl -s -o /dev/null "http://localhost:$PORT/"; then echo "something already listens on port $PORT" >&2; exit 1; fi
    JAVA_OPTS="-Dbench.lang=$lang -Dmicronaut.netty.event-loops.default.num-threads=$loops -Xlog:gc*:file=$gclog:uptime,level,tags ${S5_JAVA_OPTS:-}" \
        serve "$SERVER_CPUS" "$APP" > "$OUT/server-$lang-$loops.log" 2>&1 &
    SERVER_PID=$!
    for _ in $(seq 1 120); do
        if curl -s -o /dev/null "http://localhost:$PORT/baseline11?a=1&b=2"; then
            # the language that answers: JavaScript numbers lose the last digit of 2^53 + 1, Java's long does not
            local answer expected
            answer="$(curl -s "http://localhost:$PORT/baseline11?a=9007199254740993&b=0")"
            expected="9007199254740993"; [ "$lang" = "typescript" ] && expected="9007199254740992"
            if [ "$answer" != "$expected" ]; then echo "the server on port $PORT is not the $lang one: it answered $answer" >&2; exit 1; fi
            return 0
        fi
        if ! kill -0 "$SERVER_PID" 2>/dev/null; then echo "the $lang server did not start, see $OUT/server-$lang-$loops.log" >&2; exit 1; fi
        sleep 0.5
    done
    echo "the $lang server did not answer in 60 s" >&2; exit 1
}

stop_server() {
    [ -n "$SERVER_PID" ] || return 0
    kill "$SERVER_PID" 2>/dev/null || true
    wait "$SERVER_PID" 2>/dev/null || true
    SERVER_PID=""
}
trap stop_server EXIT

check() { # check <description> <expected> <actual>
    if [ "$2" = "$3" ]; then echo "  ok    $1"; else echo "  FAIL  $1: expected [$2], got [$3]"; FAILED=1; fi
}

validate_lang() {
    local lang="$1" base="http://localhost:$PORT"
    echo "$lang:"
    start_server "$lang" 1 "$OUT/gc-validate-$lang.log"
    check "GET /baseline11?a=13&b=42" "55" "$(curl -s "$base/baseline11?a=13&b=42")"
    check "content type of the baseline" "text/plain" "$(curl -s -o /dev/null -w '%{content_type}' "$base/baseline11?a=13&b=42" | cut -d';' -f1)"
    check "POST with a Content-Length body" "75" "$(curl -s -H 'Content-Type: text/plain' --data-binary 20 "$base/baseline11?a=13&b=42")"
    check "POST with a chunked body" "75" "$(curl -s -H 'Content-Type: text/plain' -H 'Transfer-Encoding: chunked' --data-binary 20 "$base/baseline11?a=13&b=42")"
    check "POST with a body that is no number" "55" "$(curl -s -H 'Content-Type: text/plain' --data-binary x "$base/baseline11?a=13&b=42")"
    check "a parameter that is no number" "42" "$(curl -s "$base/baseline11?a=x&b=42")"
    local json; json="$(curl -s "$base/json/50?m=1")"
    check "count of /json/50" "50" "$(printf '%s' "$json" | grep -o '"count":[0-9]*}$' | grep -o '[0-9]*')"
    check "items of /json/50" "50" "$(printf '%s' "$json" | grep -o '"total":' | wc -l | tr -d ' ')"
    check "first item of /json/3?m=2" '{"id":1,"name":"Alpha Widget","category":"electronics","price":328,"quantity":15,"active":true,"tags":["sale","heavy-duty","popular"],"rating":{"score":48,"count":53},"total":9840}' \
        "$(curl -s "$base/json/3?m=2" | sed 's/^{"items":\[\({[^}]*}[^}]*}\).*/\1/')"
    check "content type of /json" "application/json" "$(curl -s -o /dev/null -w '%{content_type}' "$base/json/50?m=1" | cut -d';' -f1)"
    printf '%s' "$json" > "$OUT/json-$lang.json"
    stop_server
}

requests_of() {
    case "$1" in
        baseline) echo "get.raw,post_cl.raw,post_chunked.raw" ;;
        json) echo "json-get.raw" ;;
        *) echo "unknown profile $1" >&2; exit 1 ;;
    esac
}

measure() { # measure <profile> <duration>: requests per second and p99 latency of one wrk round
    local profile="$1" duration="$2" output
    output="$(REQUESTS_DIR="$HERE/requests" REQUESTS="$(requests_of "$profile")" \
        pinned "$LOAD_CPUS" wrk -t "$THREADS" -c "$CONNS" -d "$duration" --latency -s "$HERE/requests.lua" "http://localhost:$PORT")"
    local rps p99 errors
    rps="$(printf '%s\n' "$output" | awk '/Requests\/sec/ {print $2}')"
    p99="$(printf '%s\n' "$output" | awk '$1 == "99%" {print $2}')"
    errors="$(printf '%s\n' "$output" | awk '/Non-2xx|Socket errors/ {printf "%s ", $0}')"
    echo "$rps $p99 ${errors:-none}"
}

run() {
    local results="$OUT/results.tsv"
    printf 'profile\tloops\tlang\tbest_rps\tp99_of_best\trounds_rps\terrors\n' > "$results"
    IFS=',' read -ra profiles <<< "$PROFILES"
    IFS=',' read -ra loop_counts <<< "$LOOPS"
    echo "cores=$CORES wrk threads=$THREADS connections=$CONNS rounds=$ROUNDS x $DURATION after $WARMUP; server cpus=${SERVER_CPUS:-all} load cpus=${LOAD_CPUS:-all}" | tee "$OUT/setup.txt"
    java -version 2>&1 | head -1 >> "$OUT/setup.txt"
    uname -a >> "$OUT/setup.txt"
    for loops in "${loop_counts[@]}"; do
        for lang in java typescript; do
            start_server "$lang" "$loops" "$OUT/gc-$lang-$loops.log"
            for profile in "${profiles[@]}"; do
                measure "$profile" "$WARMUP" > /dev/null
                local best=0 best_p99="" all="" errors=""
                for round in $(seq 1 "$ROUNDS"); do
                    read -r rps p99 err <<< "$(measure "$profile" "$DURATION")"
                    all="$all$rps "
                    [ "$err" = "none" ] || errors="$errors$err"
                    if awk -v a="$rps" -v b="$best" 'BEGIN { exit !(a > b) }'; then best="$rps"; best_p99="$p99"; fi
                done
                printf '%s\t%s\t%s\t%s\t%s\t%s\t%s\n' "$profile" "$loops" "$lang" "$best" "$best_p99" "${all% }" "${errors:-none}" | tee -a "$results"
            done
            stop_server
        done
    done
    echo
    echo "TypeScript as a share of Java (best rounds):"
    awk -F'\t' 'NR > 1 { key = $1 "\t" $2; if ($3 == "java") java[key] = $4; else ts[key] = $4 }
        END { for (k in java) if (k in ts) printf "  %s loops=%s  %.0f%%\n", substr(k, 1, index(k, "\t") - 1), substr(k, index(k, "\t") + 1), 100 * ts[k] / java[k] }' "$results" | sort
    echo "results: $results"
}

case "$command" in
    validate) FAILED=0; validate_lang java; validate_lang typescript
        if cmp -s "$OUT/json-java.json" "$OUT/json-typescript.json"; then echo "the /json/50 bodies of both servers are the same"; else echo "FAIL the /json/50 bodies differ: $OUT/json-java.json, $OUT/json-typescript.json"; FAILED=1; fi
        exit "$FAILED" ;;
    run) run ;;
    *) usage ;;
esac
