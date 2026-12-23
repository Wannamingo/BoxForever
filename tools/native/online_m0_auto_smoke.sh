#!/system/bin/sh
# Run under Android shell with an online_m0_smoke binary built from this tree.
set -eu

binary=${1:?pass the path to online_m0_smoke}
scratch=$(mktemp -d /data/local/tmp/bf-m0-auto.XXXXXXXX)
first= second= relay=
events='^(test network:|hakuX-online-m0: (route=|transport gen=|local SDP|SDP rejected|could not)|peer [0-9]+ received|PASS:|FAIL:|missing verified frames)'

stop() {
    for pid in "$@"; do
        if [ -n "$pid" ]; then
            kill "$pid" 2>/dev/null || true
            wait "$pid" 2>/dev/null || true
        fi
    done
}

cleanup() {
    status=$?
    stop "$first" "$second" "$relay"
    if [ "$status" -ne 0 ]; then
        for log in "$scratch"/*/peer-*.log; do
            printf '%s\n' "${log##*/}" >&2
            grep -E "$events|^sample " "$log" 2>/dev/null | tail -28 || true
        done
    fi
    rm -rf -- "$scratch"
}
trap cleanup EXIT
trap 'exit 1' HUP INT TERM
umask 077

wait_file() {
    tries=0
    while [ ! -s "$1" ] && [ "$tries" -lt 100 ]; do
        sleep .1
        tries=$((tries + 1))
    done
    test -s "$1"
}

send_description() {
    local from="$1" to="$2" expected="$3"
    if ! wait_file "$from/local.sdp"; then
        printf 'Timed out waiting for %s SDP\n' "${from##*/}" >&2
        return 1
    fi
    if ! grep -q '^a=candidate:.* typ host' "$from/local.sdp"; then
        printf '%s SDP has no host candidate\n' "${from##*/}" >&2
        return 1
    fi
    if [ "$expected" != unavailable ] && ! grep -q '^a=candidate:.* typ relay' "$from/local.sdp"; then
        printf '%s SDP has no TURN candidate\n' "${from##*/}" >&2
        return 1
    fi
    cp "$from/local.sdp" "$to/remote.sdp.tmp"
    mv "$to/remote.sdp.tmp" "$to/remote.sdp"
}

run_pair() {
    arm=$1
    expected=$2
    directory="$scratch/$arm"
    a="$directory/a"
    b="$directory/b"
    mkdir "$directory" "$a" "$b"
    printf '\n%s: AUTO, expected=%s\n' "$arm" "$expected"

    "$binary" --loopback-relay > "$directory/port" 2> "$directory/relay.log" &
    relay=$!
    wait_file "$directory/port"
    port=$(cat "$directory/port")
    printf 'offer' > "$a/role"
    printf 'answer' > "$b/role"
    for peer in "$a" "$b"; do
        printf 'auto' > "$peer/policy"
        if [ "$expected" != unavailable ]; then
            printf 'turn:boxforever-local-smoke:boxforever-local-smoke@127.0.0.1:%s' "$port" > "$peer/ice-server"
        fi
    done

    (
        if [ "$arm" != unrestricted ]; then export BF_SMOKE_TURN_ONLY_PORT="$port"; fi
        exec "$binary" "$a" 1 2
    ) > "$directory/peer-a.log" 2>&1 &
    first=$!
    (
        if [ "$arm" != unrestricted ]; then export BF_SMOKE_TURN_ONLY_PORT="$port"; fi
        exec "$binary" "$b" 2 1
    ) > "$directory/peer-b.log" 2>&1 &
    second=$!

    send_description "$a" "$b" "$expected"
    send_description "$b" "$a" "$expected"

    if [ "$expected" = unavailable ]; then
        sleep 8
        kill -0 "$first" "$second"
        for log in "$directory/peer-a.log" "$directory/peer-b.log"; do
            grep -q 'blocked non-TURN UDP' "$log"
            if grep -Eq 'route=(direct|relay)|^PASS:' "$log"; then return 1; fi
        done
        stop "$first" "$second"
    else
        deadline=$(( $(date +%s) + 33 ))
        for log in "$directory/peer-a.log" "$directory/peer-b.log"; do
            until grep -q '^peer [0-9][0-9]* received both Ethernet frame sizes' "$log"; do
                if [ "$(date +%s)" -ge "$deadline" ] || ! kill -0 "$first" "$second" 2>/dev/null; then
                    printf '%s timed out waiting for both guest frame sizes\n' "${log##*/}" >&2
                    return 1
                fi
                sleep .2
            done
            if ! grep -q "route=$expected" "$log" || grep -Eq 'foreign=[1-9][0-9]*' "$log"; then return 1; fi
            if [ "$expected" = relay ]; then
                grep -q '^test network: blocked non-TURN UDP' "$log"
                if grep -q 'route=direct' "$log"; then return 1; fi
            fi
        done
        stop "$first" "$second"
    fi
    first= second=
    stop "$relay"
    relay=
    printf 'SDP exchanged in full\n'
    grep -Eh "$events" "$directory"/peer-*.log
}

run_pair unrestricted direct
run_pair blocked-no-turn unavailable
run_pair blocked-with-turn relay
