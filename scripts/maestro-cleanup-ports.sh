#!/usr/bin/env bash
# maestro-cleanup-ports.sh
# Finds Maestro ports where test execution has completed and they are ready to be released.
# Optionally kills the lingering processes and removes stale ADB port forwards.
#
# Usage:
#   ./maestro-cleanup-ports.sh           # list only (dry-run)
#   ./maestro-cleanup-ports.sh --kill    # kill processes + remove stale ADB forwards

set -uo pipefail

# ─── Config ──────────────────────────────────────────────────────────────────
ANDROID_PORT_MIN=7001
ANDROID_PORT_MAX=7501
IOS_PORT_MIN=22087
IOS_PORT_MAX=22587
SESSION_FILE="$HOME/.maestro/sessions"
SESSION_EXPIRY_MS=21000   # matches SessionStore.kt (21 seconds)
DRY_RUN=true

[[ "${1:-}" == "--kill" ]] && DRY_RUN=false

# ─── Helpers ─────────────────────────────────────────────────────────────────
now_ms() {
    # date +%s%3N works on Linux (GNU date); on macOS it emits a trailing "N"
    local result
    result=$(date +%s%3N 2>/dev/null)
    if echo "$result" | grep -q 'N'; then
        # macOS / BSD date: no millisecond support — use python3 or awk fallback
        if command -v python3 &>/dev/null; then
            python3 -c 'import time; print(int(time.time()*1000))'
        elif command -v python &>/dev/null; then
            python -c 'import time; print(int(time.time()*1000))'
        else
            # Last resort: seconds * 1000 (1s precision, still fine for 21s expiry)
            echo $(( $(date +%s) * 1000 ))
        fi
    else
        echo "$result"
    fi
}

is_in_maestro_range() {
    local port=$1
    if [[ $port -ge $ANDROID_PORT_MIN && $port -le $ANDROID_PORT_MAX ]]; then return 0; fi
    if [[ $port -ge $IOS_PORT_MIN     && $port -le $IOS_PORT_MAX     ]]; then return 0; fi
    return 1
}

port_has_listener() {
    local port=$1
    lsof -iTCP:"$port" -sTCP:LISTEN -P -n &>/dev/null 2>&1
}

# Temp files used in place of associative arrays (bash 3.2 compat)
TMP_DIR=$(mktemp -d)
DEAD_PROCS="$TMP_DIR/dead_procs"   # lines: "port pid"
STALE_ADB="$TMP_DIR/stale_adb"    # lines: "serial port"
EXPIRED_SESSIONS="$TMP_DIR/expired" # lines: "key"
touch "$DEAD_PROCS" "$STALE_ADB" "$EXPIRED_SESSIONS"

cleanup_tmp() { rm -rf "$TMP_DIR"; }
trap cleanup_tmp EXIT

# ─── 1. Parse session store: find expired entries ─────────────────────────────
echo "━━━ Session Store: $SESSION_FILE ━━━"
active_count=0
expired_count=0

if [[ -f "$SESSION_FILE" && -s "$SESSION_FILE" ]]; then
    now=$(now_ms)
    while IFS='=' read -r key ts; do
        [[ -z "$key" || -z "$ts" ]] && continue
        age=$(( now - ts ))
        platform=$(echo "$key" | cut -d_ -f1)
        session_id=$(echo "$key" | cut -d_ -f2-)
        if (( age >= SESSION_EXPIRY_MS )); then
            echo "$key" >> "$EXPIRED_SESSIONS"
            expired_count=$(( expired_count + 1 ))
            printf "  [EXPIRED] %-10s session=%-36s  age=%ds\n" \
                "$platform" "$session_id" "$(( age / 1000 ))"
        else
            active_count=$(( active_count + 1 ))
            printf "  [ACTIVE ] %-10s session=%-36s  age=%ds (expires in %ds)\n" \
                "$platform" "$session_id" "$(( age / 1000 ))" "$(( (SESSION_EXPIRY_MS - age) / 1000 ))"
        fi
    done < "$SESSION_FILE"
else
    echo "  (no session file found — no active Maestro sessions)"
fi
echo ""

# ─── 2. Find Java/Maestro processes listening on Maestro ports ────────────────
echo "━━━ Processes Listening on Maestro Ports ━━━"
found_any_proc=false

while IFS= read -r line; do
    pid=$(echo "$line" | awk '{print $2}')
    # Handle all lsof address formats:
    #   macOS:  *:7001  or  127.0.0.1:7001
    #   Linux:  :::7001  or  0.0.0.0:7001  or  127.0.0.1:7001
    port=$(echo "$line" | grep -oE '(\*|:{2,3}|[0-9]+\.[0-9]+\.[0-9]+\.[0-9]+):[0-9]+' | grep -oE '[0-9]+$')

    [[ -z "$port" ]] && continue
    is_in_maestro_range "$port" || continue
    found_any_proc=true

    cmd=$(ps -p "$pid" -o args= 2>/dev/null || true)

    if echo "$cmd" | grep -qi "maestro"; then
        printf "  [LIVE  ] port=%-5s  pid=%-6s  %s\n" "$port" "$pid" "$(echo "$cmd" | cut -c1-80)"
    else
        echo "$port $pid" >> "$DEAD_PROCS"
        printf "  [STALE ] port=%-5s  pid=%-6s  %s\n" "$port" "$pid" "$(echo "$cmd" | cut -c1-80)"
    fi
done < <(lsof -iTCP -sTCP:LISTEN -P -n 2>/dev/null | grep -E "^java|^maestro" || true)

if ! $found_any_proc; then
    echo "  (no Java/Maestro processes found listening on Maestro port ranges)"
fi
echo ""

# ─── 3. ADB port forwards (Android) ──────────────────────────────────────────
echo "━━━ ADB Port Forwards ━━━"
found_any_adb=false

if command -v adb &>/dev/null; then
    while IFS= read -r line; do
        [[ -z "$line" ]] && continue
        serial=$(echo "$line" | awk '{print $1}')
        host_port=$(echo "$line" | awk '{print $2}' | grep -oE '[0-9]+$')

        [[ -z "$host_port" ]] && continue
        is_in_maestro_range "$host_port" || continue
        found_any_adb=true

        if port_has_listener "$host_port"; then
            printf "  [ACTIVE] device=%-20s  host_port=%s  (process still listening)\n" "$serial" "$host_port"
        else
            echo "$serial $host_port" >> "$STALE_ADB"
            printf "  [STALE ] device=%-20s  host_port=%s  (no listener — safe to remove)\n" "$serial" "$host_port"
        fi
    done < <(adb forward --list 2>/dev/null || true)

    if ! $found_any_adb; then
        echo "  (no ADB port forwards in Maestro port ranges)"
    fi
else
    echo "  (adb not found in PATH — skipping)"
fi
echo ""

# ─── 4. Summary ───────────────────────────────────────────────────────────────
echo "━━━ Summary ━━━"
dead_proc_count=$(wc -l < "$DEAD_PROCS" | tr -d ' ')
stale_adb_count=$(wc -l < "$STALE_ADB" | tr -d ' ')

echo "  Expired sessions   : $expired_count"
echo "  Stale port procs   : $dead_proc_count"
echo "  Stale ADB forwards : $stale_adb_count"
echo ""

total_stale=$(( expired_count + dead_proc_count + stale_adb_count ))

if [[ $total_stale -eq 0 ]]; then
    echo "  Nothing to clean up. All Maestro sessions appear active."
    exit 0
fi

if $DRY_RUN; then
    echo "  Dry-run mode — no changes made."
    echo "  Run with --kill to clean up:"
    echo "    $0 --kill"
    exit 0
fi

# ─── 5. Cleanup (--kill mode) ─────────────────────────────────────────────────
echo "━━━ Cleaning Up ━━━"

# Kill stale listening processes
if [[ -s "$DEAD_PROCS" ]]; then
    while read -r port pid; do
        echo "  Killing PID $pid (holding port $port)..."
        kill -9 "$pid" 2>/dev/null && echo "    killed." || echo "    already gone."
    done < "$DEAD_PROCS"
fi

# Remove stale ADB forwards
if [[ -s "$STALE_ADB" ]]; then
    while read -r serial port; do
        echo "  Removing ADB forward tcp:$port on $serial..."
        adb -s "$serial" forward --remove "tcp:$port" 2>/dev/null \
            && echo "    removed." || echo "    failed (already gone?)."
    done < "$STALE_ADB"
fi

# Prune expired session file entries
if [[ $expired_count -gt 0 && -f "$SESSION_FILE" ]]; then
    echo "  Pruning $expired_count expired entries from session store..."
    tmp_session=$(mktemp)
    now=$(now_ms)
    while IFS='=' read -r key ts; do
        [[ -z "$key" || -z "$ts" ]] && continue
        age=$(( now - ts ))
        if (( age < SESSION_EXPIRY_MS )); then
            echo "$key=$ts" >> "$tmp_session"
        fi
    done < "$SESSION_FILE"
    mv "$tmp_session" "$SESSION_FILE"
    echo "    done."
fi

echo ""
echo "Cleanup complete."
