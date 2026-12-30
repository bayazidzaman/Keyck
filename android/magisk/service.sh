#!/system/bin/sh
# Keyck Magisk boot auto-start script (/data/adb/service.d/keyck-daemon.sh)
# Uses a PID file so restarting never kills the caller's shell (fixes exit code 143).

while [ "$(getprop sys.boot_completed)" != "1" ]; do
    sleep 2
done

DAEMON_JAR="/data/adb/keyck/keyck-daemon.jar"
if [ ! -f "$DAEMON_JAR" ]; then
    DAEMON_JAR="/data/local/tmp/keyck-daemon.jar"
fi

if [ ! -f "$DAEMON_JAR" ]; then
    exit 1
fi

PIDFILE="/data/local/tmp/keyck-daemon.pid"
if [ -f "$PIDFILE" ]; then
    OLD_PID="$(cat "$PIDFILE" 2>/dev/null)"
    if [ -n "$OLD_PID" ]; then
        kill "$OLD_PID" 2>/dev/null
    fi
    rm -f "$PIDFILE"
fi
# Clean up any legacy daemon not tracked by PID file
for p in /proc/[0-9]*; do
    if [ -r "$p/cmdline" ]; then
        case "$(tr '\0' ' ' < "$p/cmdline" 2>/dev/null)" in
            "app_process / com.keyck.daemon.DaemonMain"*)
                kill "${p##*/}" 2>/dev/null
                ;;
        esac
    fi
done
sleep 0.3

# Double-fork + setsid so su exit never kills daemon startup
(setsid env CLASSPATH="$DAEMON_JAR" app_process / com.keyck.daemon.DaemonMain >/data/local/tmp/keyck-daemon.log 2>&1 </dev/null & echo $! > "$PIDFILE")

# Wait up to 2s until @keyck_input_daemon socket binds
i=0
while [ $i -lt 20 ]; do
    if grep -q "keyck_input_daemon" /proc/net/unix 2>/dev/null; then
        exit 0
    fi
    sleep 0.1
    i=$((i + 1))
done
exit 0
