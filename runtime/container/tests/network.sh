#!/bin/bash
# Offline regression on a running test system with Docker, Podman, nc and curl.
# No registry access. Only publish into a verified private daemon namespace.
set -euo pipefail
export CONTAINER_HOST=unix:///run/podman/podman.sock
test ! -e /run/dsh-net/lan || { echo 'Disable external TCP sharing for this test'; exit 1; }
systemctl start docker podman
private=$(systemctl show -p MainPID --value dsh-netns.service)
ns=$(readlink /proc/"$private"/ns/net)
test "$ns" != "$(readlink /proc/self/ns/net)"
test "$(readlink /proc/self/ns/net)" = "$(readlink /proc/1/ns/net)"
for service in containerd docker podman; do
    pid=$(systemctl show -p MainPID --value "$service.service")
    test "$(readlink /proc/"$pid"/ns/net)" = "$ns"
done
nsenter -t "$private" -n ip -4 route show default | grep 'via 10.0.2.2 dev eth0'
nsenter -t "$private" -n ip -6 route show default | grep 'dev eth0'

tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
mkdir -p "$tmp"/{bin,dev,etc,proc,run,sys,tmp}
cp -L /bin/sh /bin/nc "$tmp/bin/"
ldd "$tmp"/bin/* | awk 'NF > 1 {for(i=1;i<=NF;i++) if ($i ~ /^\//) print $i}' |
    sort -u | xargs cp -L --parents -t "$tmp"
for engine in docker podman; do (
    tag=localhost/dsh-test-${tmp##*.}
    tag=${tag,,}:local
    tar -C "$tmp" -cf - . | "$engine" import - "$tag" >/dev/null
    id=
    trap 'if [[ -n $id ]]; then "$engine" rm -f "$id" >/dev/null; fi; "$engine" rmi "$tag" >/dev/null' EXIT
    for addr in '127.0.0.1::8080' '8080'; do
        id=$("$engine" run -d --pull never -p "$addr" "$tag" /bin/sh -c \
          "printf 'HTTP/1.0 200 OK\\r\\nContent-Length: 2\\r\\n\\r\\nok' | /bin/nc -l -p 8080")
        port=$("$engine" port "$id" 8080/tcp | awk -F: 'NR==1 {print $NF}')
        [[ $port =~ ^[0-9]+$ ]]
        sleep 3
        test "$(ss -H -ltn "sport = :$port" | awk '{print $4}')" = "127.0.0.1:$port"
        test "$(curl --noproxy '*' -fsS --max-time 3 "http://127.0.0.1:$port/")" = ok
        "$engine" rm -f "$id" >/dev/null
        id=
        sleep 3
        test -z "$(ss -H -ltn "sport = :$port")"
        echo "$engine -p $addr passed"
    done
); done
