#!/bin/bash
# cx.sh SCRIPT [TIMEOUT]: runs SCRIPT (local file) in the system container as its root, at the
# app's SELinux level like the app's own dshns calls (the app must be running).
set -e
ADB=~/android-sdk/platform-tools/adb
S=/data/user/0/io.github.ccch1mneyyy.dsh_app/files/system
T=${2:-600}
LEVEL=$($ADB shell su -c "cat /proc/\$(pidof io.github.ccch1mneyyy.dsh_app)/attr/current" | tr -d '\0\r' | cut -d: -f4-)
[[ $LEVEL == s0* ]] || { echo "cx.sh: no app level (is the app running?)" >&2; exit 1; }
$ADB exec-in "su -c 'cat > $S/rootfs/tmp/x.sh'" < "$1"
$ADB shell su <<EOS
S=$S
U=\$(stat -c %u \${S%/files/system})   # the app's uid: the owner of its data directory (differs per device)
chown \$U:\$U \$S/rootfs/tmp/x.sh && chcon u:object_r:app_data_file:$LEVEL \$S/rootfs/tmp/x.sh
L=\$(ls /data/app/*/io.github.ccch1mneyyy.dsh_app*/lib/arm64/libdshns.so | head -1)
F=/data/local/tmp/cx.fifo; rm -f \$F; mkfifo \$F; sleep $T > \$F & H=\$!
su \$U -c "su -W --ksu-no-new-privs -c '\$L exec --name dsh --state \$S/state --level $LEVEL -- /bin/bash /tmp/x.sh'" < \$F 2>&1
echo "exit=\$?"
kill \$H; rm -f \$F
EOS
