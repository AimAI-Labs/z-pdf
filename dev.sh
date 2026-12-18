#!/bin/sh
set -eu

script_dir=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
script_path="$script_dir/$(basename -- "$0")"
backend_dir="$script_dir/backend"
frontend_dir="$script_dir/frontend"
frontend_entry="$frontend_dir/node_modules/vite-plus/bin/vp"
frontend_vite_metadata="$frontend_dir/node_modules/.vite/deps/_metadata.json"
dev_dir="$script_dir/dist/dev"
build_dir="$dev_dir/backend"
backend_jar="$build_dir/zpdf-core.jar"
lock_file="$dev_dir/launch.lock"
backend_port=8080
frontend_port=5173
frontend_host=${ZPDF_FRONTEND_HOST:-0.0.0.0}

total_mem_mb=${ZPDF_DEV_MEMORY_MB:-512}
soft_mem_mb=${ZPDF_DEV_MEMORY_HIGH_MB:-448}
warmup_mem_mb=${ZPDF_WARMUP_MEMORY_MB:-768}
swap_max=${ZPDF_DEV_MEMORY_SWAP_MAX:-0}

backend_xms=${ZPDF_BACKEND_XMS:-32m}
backend_xmx=${ZPDF_BACKEND_XMX:-128m}
backend_metaspace=${ZPDF_BACKEND_METASPACE:-96m}
backend_codecache=${ZPDF_BACKEND_CODECACHE:-32m}
backend_direct_mem=${ZPDF_BACKEND_DIRECT_MEM:-32m}
backend_xss=${ZPDF_BACKEND_XSS:-256k}
backend_tomcat_threads=${ZPDF_BACKEND_TOMCAT_THREADS:-16}

frontend_old_space_mb=${ZPDF_FRONTEND_MAX_OLD_SPACE_MB:-144}
maven_xmx=${ZPDF_MAVEN_XMX:-256m}
stage=${ZPDF_DEV_STAGE:-prepare}

is_positive_int() {
    case "$1" in
        ''|*[!0-9]*) return 1 ;;
        *) [ "$1" -gt 0 ] ;;
    esac
}

if ! is_positive_int "$total_mem_mb"; then
    echo "Invalid ZPDF_DEV_MEMORY_MB: $total_mem_mb" >&2
    exit 1
fi

if ! is_positive_int "$warmup_mem_mb"; then
    echo "Invalid ZPDF_WARMUP_MEMORY_MB: $warmup_mem_mb" >&2
    exit 1
fi

if ! is_positive_int "$frontend_old_space_mb"; then
    echo "Invalid ZPDF_FRONTEND_MAX_OLD_SPACE_MB: $frontend_old_space_mb" >&2
    exit 1
fi

resolve_mise() {
    if command -v mise >/dev/null 2>&1; then
        command -v mise
        return 0
    fi
    for candidate in /home/linuxbrew/.linuxbrew/bin/mise "$HOME/.local/bin/mise"; do
        if [ -x "$candidate" ]; then
            printf '%s\n' "$candidate"
            return 0
        fi
    done
    return 1
}

mise_bin=$(resolve_mise || true)
if [ -z "$mise_bin" ]; then
    echo "Could not locate mise on PATH or standard install locations." >&2
    exit 1
fi

if [ ! -f "$frontend_entry" ]; then
    echo "Missing frontend entry: $frontend_entry" >&2
    echo "Run 'mise exec -- pnpm install --frozen-lockfile' from the repository root first." >&2
    exit 1
fi

mvnd_bin=$("$mise_bin" which mvnd 2>/dev/null || true)
if [ -z "$mvnd_bin" ]; then
    echo "Could not locate the mvnd installation managed by mise." >&2
    exit 1
fi

maven_bin="$(dirname -- "$(dirname -- "$mvnd_bin")")/mvn/bin/mvn"
if [ ! -x "$maven_bin" ]; then
    echo "Could not locate Maven executable at: $maven_bin" >&2
    exit 1
fi

has_systemd_scope() {
    command -v systemd-run >/dev/null 2>&1 && \
        systemd-run --user --scope --quiet \
            -p MemoryAccounting=yes \
            -p "MemoryMax=${total_mem_mb}M" \
            -p "MemorySwapMax=${swap_max}" \
            -- true >/dev/null 2>&1
}

run_in_transient_scope() {
    unit_prefix=$1
    desc=$2
    shift 2
    if [ "${scope_mode:-fallback}" = "cgroup" ]; then
        if is_positive_int "$soft_mem_mb" && [ "$soft_mem_mb" -lt "$total_mem_mb" ]; then
            systemd-run --user --scope --quiet \
                --unit="${unit_prefix}-$$" \
                --description="$desc" \
                -p MemoryAccounting=yes \
                -p "MemoryHigh=${soft_mem_mb}M" \
                -p "MemoryMax=${total_mem_mb}M" \
                -p "MemorySwapMax=${swap_max}" \
                -- "$@"
        else
            systemd-run --user --scope --quiet \
                --unit="${unit_prefix}-$$" \
                --description="$desc" \
                -p MemoryAccounting=yes \
                -p "MemoryMax=${total_mem_mb}M" \
                -p "MemorySwapMax=${swap_max}" \
                -- "$@"
        fi
    else
        "$@"
    fi
}

lock_open=0
warmup_pid=
warmup_unit=
backend_pid=
frontend_pid=
cleaning_up=0
stopping=0

acquire_lock() {
    mkdir -p "$dev_dir"
    exec 9>"$lock_file"
    if ! flock -n 9; then
        exec 9>&-
        echo "Another dev.sh launch is already in progress." >&2
        exit 1
    fi
    lock_open=1
}

close_lock() {
    if [ "$lock_open" -eq 1 ]; then
        exec 9>&-
        lock_open=0
    fi
}

kill_tree() {
    sig=$1
    pid=$2
    if [ -z "$pid" ]; then
        return 0
    fi
    pkill -"$sig" -P "$pid" 2>/dev/null || true
    kill -"$sig" "$pid" 2>/dev/null || true
}

stop_tracked_pid() {
    pid=$1
    unit=$2
    if [ -z "$pid" ]; then
        return 0
    fi
    if kill -0 "$pid" 2>/dev/null; then
        kill_tree TERM "$pid"
        ticks=0
        while [ "$ticks" -lt 25 ]; do
            if ! kill -0 "$pid" 2>/dev/null; then
                break
            fi
            sleep 0.2
            ticks=$((ticks + 1))
        done
        if kill -0 "$pid" 2>/dev/null; then
            kill_tree KILL "$pid"
        fi
    fi
    if [ -n "$unit" ] && command -v systemctl >/dev/null 2>&1; then
        systemctl --user stop "${unit}.scope" 2>/dev/null || true
    fi
    wait "$pid" 2>/dev/null || true
}

cleanup() {
    if [ "$cleaning_up" -eq 1 ]; then
        return 0
    fi
    cleaning_up=1

    stop_tracked_pid "$warmup_pid" "$warmup_unit"

    for pid in "$backend_pid" "$frontend_pid"; do
        if [ -n "$pid" ] && kill -0 "$pid" 2>/dev/null; then
            kill_tree TERM "$pid"
        fi
    done

    ticks=0
    while [ "$ticks" -lt 15 ]; do
        any_alive=0
        for pid in "$backend_pid" "$frontend_pid"; do
            if [ -n "$pid" ] && kill -0 "$pid" 2>/dev/null; then
                any_alive=1
                break
            fi
        done
        if [ "$any_alive" -eq 0 ]; then
            break
        fi
        sleep 0.2
        ticks=$((ticks + 1))
    done

    for pid in "$backend_pid" "$frontend_pid"; do
        if [ -n "$pid" ] && kill -0 "$pid" 2>/dev/null; then
            kill_tree KILL "$pid"
        fi
    done

    for pid in "$backend_pid" "$frontend_pid"; do
        if [ -n "$pid" ]; then
            wait "$pid" 2>/dev/null || true
        fi
    done

    close_lock
}

handle_signal() {
    sig_code=$1
    stopping=1
    exit "$sig_code"
}

trap cleanup EXIT
trap 'handle_signal 130' INT
trap 'handle_signal 143' TERM
trap 'handle_signal 129' HUP

read_proc_comm() {
    pid=$1
    if [ -r "/proc/$pid/comm" ]; then
        tr -d '\r\n' < "/proc/$pid/comm" 2>/dev/null || true
    fi
}

read_proc_cmdline() {
    pid=$1
    if [ -r "/proc/$pid/cmdline" ]; then
        tr '\0' ' ' < "/proc/$pid/cmdline" 2>/dev/null || true
    fi
}

contains_literal() {
    haystack=$1
    needle=$2
    case "$haystack" in
        *"$needle"*) return 0 ;;
        *) return 1 ;;
    esac
}

get_port_pids() {
    port=$1
    ss_out=$(ss -H -ltnp "sport = :$port" 2>/dev/null || true)
    if [ -z "$ss_out" ]; then
        return 0
    fi
    pids=$(printf '%s\n' "$ss_out" | grep -o 'pid=[0-9][0-9]*' | cut -d= -f2 | sort -u || true)
    if [ -z "$pids" ]; then
        echo "Port $port is in use by another process." >&2
        return 1
    fi
    printf '%s\n' "$pids"
}

test_project_listener() {
    port=$1
    pid=$2
    comm=$(read_proc_comm "$pid")
    cmd=$(read_proc_cmdline "$pid")
    if [ -z "$comm" ] || [ -z "$cmd" ]; then
        return 1
    fi

    if [ "$port" -eq "$frontend_port" ]; then
        [ "$comm" = "node" ] || [ "$comm" = "MainThread" ] || return 1
        contains_literal "$cmd" "$frontend_dir/node_modules/" || return 1
        contains_literal "$cmd" "vite" || return 1
        return 0
    fi

    [ "$comm" = "java" ] || return 1
    if contains_literal "$cmd" " -jar " && contains_literal "$cmd" "$backend_jar"; then
        return 0
    fi

    if ! contains_literal "$cmd" "io.github.aimailabs.zpdf.ZpdfCoreApplication"; then
        return 1
    fi

    for token in $cmd; do
        case "$token" in
            @*spring-boot-*.argfile)
                argfile=${token#@}
                if [ -r "$argfile" ]; then
                    cmd="$cmd $(cat "$argfile" 2>/dev/null || true)"
                fi
                ;;
        esac
    done

    contains_literal "$cmd" "$backend_dir/target/classes"
}

collect_project_pids() {
    found_pids=""
    for port in "$backend_port" "$frontend_port"; do
        port_pids=$(get_port_pids "$port") || return 1
        for pid in $port_pids; do
            if [ ! -d "/proc/$pid" ]; then
                continue
            fi
            if ! test_project_listener "$port" "$pid"; then
                echo "Port $port is in use by another process (PID $pid)." >&2
                return 1
            fi
            case " $found_pids " in
                *" $pid "*) ;;
                *) found_pids="${found_pids:+$found_pids }$pid" ;;
            esac
        done
    done
    printf '%s\n' "$found_pids"
}

ports_busy() {
    for port in "$backend_port" "$frontend_port"; do
        ss_out=$(ss -H -ltnp "sport = :$port" 2>/dev/null || true)
        if [ -n "$ss_out" ]; then
            return 0
        fi
    done
    return 1
}

wait_for_port_ready() {
    port=$1
    expected_pid=$2
    name=$3
    max_ticks=$4
    other_pid=${5:-}
    other_name=${6:-}

    ticks=0
    while :; do
        if ! kill -0 "$expected_pid" 2>/dev/null; then
            rc=0
            wait "$expected_pid" || rc=$?
            echo "$name exited with code $rc." >&2
            return 1
        fi
        if [ -n "$other_pid" ] && ! kill -0 "$other_pid" 2>/dev/null; then
            rc=0
            wait "$other_pid" || rc=$?
            echo "$other_name exited with code $rc." >&2
            return 1
        fi

        port_pids=$(get_port_pids "$port") || return 1
        if [ -n "$port_pids" ]; then
            port_ok=0
            for pid in $port_pids; do
                if [ ! -d "/proc/$pid" ]; then
                    continue
                fi
                if ! test_project_listener "$port" "$pid"; then
                    echo "Port $port is in use by another process (PID $pid)." >&2
                    return 1
                fi
                port_ok=1
            done
            if [ "$port_ok" -eq 1 ]; then
                return 0
            fi
        fi

        if [ "$ticks" -ge "$max_ticks" ]; then
            echo "$name startup timed out." >&2
            return 1
        fi
        sleep 0.5
        ticks=$((ticks + 1))
    done
}

reap_legacy_launchers() {
    for proc_dir in /proc/[0-9]*; do
        pid=${proc_dir##*/}
        comm=$(read_proc_comm "$pid")
        if [ "$comm" != "java" ]; then
            continue
        fi
        cmd=$(read_proc_cmdline "$pid")
        if contains_literal "$cmd" "-Dmaven.multiModuleProjectDirectory=$backend_dir" && \
            contains_literal "$cmd" "spring-boot:run" && \
            contains_literal "$cmd" "--server.port=$backend_port"
        then
            kill_tree TERM "$pid"
        fi
    done
}

if [ "$stage" = "prepare" ]; then
    if has_systemd_scope; then
        scope_mode=cgroup
    else
        echo "Warning: systemd-run --user cgroup scope unavailable; falling back to JVM/Node memory flags only." >&2
        scope_mode=fallback
    fi

    acquire_lock

    running_pids=$(collect_project_pids)
    reap_legacy_launchers

    if [ -n "$running_pids" ]; then
        echo "Restarting frontend and backend..."
        for pid in $running_pids; do
            kill_tree TERM "$pid"
        done

        ticks=0
        while ports_busy; do
            if [ "$ticks" -ge 40 ]; then
                echo "The development ports did not close." >&2
                exit 1
            fi
            if [ "$ticks" -eq 20 ]; then
                for pid in $running_pids; do
                    if kill -0 "$pid" 2>/dev/null; then
                        kill_tree KILL "$pid"
                    fi
                done
            fi
            sleep 0.25
            ticks=$((ticks + 1))
        done
    else
        echo "Starting frontend and backend..."
    fi

    echo "Building backend..."
    (
        exec 9>&-
        cd "$backend_dir"
        export MAVEN_OPTS="-Xms32m -Xmx${maven_xmx} -XX:MaxMetaspaceSize=128m -XX:ReservedCodeCacheSize=48m -XX:+UseSerialGC -XX:TieredStopAtLevel=1"
        run_in_transient_scope "zpdf-build" "zpdf backend build (max ${total_mem_mb}M)" \
            "$mise_bin" exec -- "$maven_bin" -B -Dmaven.test.skip=true "-Dzpdf.build.directory=$build_dir" package
    )

    if [ ! -f "$frontend_vite_metadata" ]; then
        echo "Warming frontend dependency cache..."
        warmup_unit="zpdf-vite-warmup-$$"
        (
            exec 9>&-
            cd "$frontend_dir"
            export RAYON_NUM_THREADS=1
            export TOKIO_WORKER_THREADS=1
            export UV_THREADPOOL_SIZE=1
            export NODE_OPTIONS="--max-old-space-size=${frontend_old_space_mb}"
            if [ "$scope_mode" = "cgroup" ]; then
                exec systemd-run --user --scope --quiet \
                    --unit="$warmup_unit" \
                    --description="zpdf frontend warmup (max ${warmup_mem_mb}M)" \
                    -p MemoryAccounting=yes \
                    -p "MemoryMax=${warmup_mem_mb}M" \
                    -p "MemorySwapMax=${swap_max}" \
                    -- "$mise_bin" exec -- node \
                        "--max-old-space-size=${frontend_old_space_mb}" \
                        "$frontend_entry" dev --host 127.0.0.1 --port "$frontend_port" --strictPort --clearScreen false
            else
                exec "$mise_bin" exec -- node \
                    "--max-old-space-size=${frontend_old_space_mb}" \
                    "$frontend_entry" dev --host 127.0.0.1 --port "$frontend_port" --strictPort --clearScreen false
            fi
        ) &
        warmup_pid=$!

        poked=0
        warmup_ticks=0
        while [ ! -f "$frontend_vite_metadata" ]; do
            if ! kill -0 "$warmup_pid" 2>/dev/null; then
                rc=0
                wait "$warmup_pid" || rc=$?
                warmup_pid=
                echo "Frontend dependency warmup exited unexpectedly (code $rc)." >&2
                exit 1
            fi
            if [ "$poked" -eq 0 ]; then
                port_pids=$(get_port_pids "$frontend_port" 2>/dev/null || true)
                if [ -n "$port_pids" ]; then
                    poked=1
                    if command -v curl >/dev/null 2>&1; then
                        curl -fsS --max-time 5 "http://127.0.0.1:${frontend_port}/" >/dev/null 2>&1 || true
                    fi
                fi
            fi
            if [ "$warmup_ticks" -ge 180 ]; then
                echo "Frontend dependency warmup timed out." >&2
                exit 1
            fi
            sleep 0.5
            warmup_ticks=$((warmup_ticks + 1))
        done

        stop_tracked_pid "$warmup_pid" "$warmup_unit"
        warmup_pid=
        warmup_unit=

        port_ticks=0
        while [ -n "$(ss -H -ltnp "sport = :$frontend_port" 2>/dev/null || true)" ]; do
            if [ "$port_ticks" -ge 20 ]; then
                echo "Frontend warmup port $frontend_port did not close." >&2
                exit 1
            fi
            sleep 0.25
            port_ticks=$((port_ticks + 1))
        done
    fi

    close_lock

    if [ "$scope_mode" = "cgroup" ]; then
        scope_unit="zpdf-dev-$$"
        if is_positive_int "$soft_mem_mb" && [ "$soft_mem_mb" -lt "$total_mem_mb" ]; then
            exec systemd-run --user --scope --quiet \
                --unit="$scope_unit" \
                --description="zpdf dev (backend + frontend, max ${total_mem_mb}M)" \
                -p MemoryAccounting=yes \
                -p "MemoryHigh=${soft_mem_mb}M" \
                -p "MemoryMax=${total_mem_mb}M" \
                -p "MemorySwapMax=${swap_max}" \
                -- env ZPDF_DEV_STAGE=runtime ZPDF_DEV_SCOPE_UNIT="$scope_unit" ZPDF_DEV_SCOPE_MODE=cgroup \
                    /bin/sh "$script_path" "$@"
        else
            exec systemd-run --user --scope --quiet \
                --unit="$scope_unit" \
                --description="zpdf dev (backend + frontend, max ${total_mem_mb}M)" \
                -p MemoryAccounting=yes \
                -p "MemoryMax=${total_mem_mb}M" \
                -p "MemorySwapMax=${swap_max}" \
                -- env ZPDF_DEV_STAGE=runtime ZPDF_DEV_SCOPE_UNIT="$scope_unit" ZPDF_DEV_SCOPE_MODE=cgroup \
                    /bin/sh "$script_path" "$@"
        fi
    fi

    ZPDF_DEV_SCOPE_MODE=fallback
fi

acquire_lock

(
    exec 9>&-
    cd "$backend_dir"
    exec "$mise_bin" exec -- java \
        "-Xms${backend_xms}" \
        "-Xmx${backend_xmx}" \
        "-XX:MaxMetaspaceSize=${backend_metaspace}" \
        "-XX:ReservedCodeCacheSize=${backend_codecache}" \
        "-XX:MaxDirectMemorySize=${backend_direct_mem}" \
        "-Xss${backend_xss}" \
        -XX:+UseSerialGC \
        -XX:TieredStopAtLevel=1 \
        -XX:MaxHeapFreeRatio=20 \
        -XX:MinHeapFreeRatio=10 \
        -jar "$backend_jar" \
        "--server.port=${backend_port}" \
        "--server.tomcat.threads.max=${backend_tomcat_threads}"
) &
backend_pid=$!

wait_for_port_ready "$backend_port" "$backend_pid" "backend" 180

(
    exec 9>&-
    cd "$frontend_dir"
    export RAYON_NUM_THREADS=1
    export TOKIO_WORKER_THREADS=1
    export UV_THREADPOOL_SIZE=1
    export NODE_OPTIONS="--max-old-space-size=${frontend_old_space_mb}"
    exec "$mise_bin" exec -- node \
        "--max-old-space-size=${frontend_old_space_mb}" \
        "$frontend_entry" dev --host "$frontend_host" --strictPort --clearScreen false
) &
frontend_pid=$!

wait_for_port_ready "$frontend_port" "$frontend_pid" "frontend" 120 "$backend_pid" "backend"

close_lock

echo "backend http://127.0.0.1:${backend_port}"
echo "frontend http://${frontend_host}:${frontend_port}"
if [ "${ZPDF_DEV_SCOPE_MODE:-fallback}" = "cgroup" ]; then
    echo "memory limit: ${total_mem_mb}M total (cgroup v2 ${ZPDF_DEV_SCOPE_UNIT}, swap=${swap_max}, backend -Xmx${backend_xmx}, frontend --max-old-space-size=${frontend_old_space_mb})"
else
    echo "memory limit: JVM -Xmx${backend_xmx} + Node --max-old-space-size=${frontend_old_space_mb} (cgroup scope unavailable)"
fi
echo "Press Ctrl+C to stop both services."

while kill -0 "$backend_pid" 2>/dev/null && kill -0 "$frontend_pid" 2>/dev/null; do
    sleep 0.5
done

if [ "$stopping" -eq 0 ]; then
    echo "A development process exited. Stopping both services."
    exit 1
fi
