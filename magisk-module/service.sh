#!/system/bin/sh
MODDIR=${0%/*}
while true; do
    [ -f "$MODDIR/disable" ] && exit 0
    [ -f "$MODDIR/remove" ] && exit 0
    [ "$(getprop sys.boot_completed)" = 1 ] && break
    sleep 5
done

app=com.sujal.livevoicemail
cli=/data/adb/lspd/cli
pm grant "$app" android.permission.RECORD_AUDIO
pm grant "$app" android.permission.POST_NOTIFICATIONS
appops set "$app" USE_FULL_SCREEN_INTENT allow
if [ -x "$cli" ]; then
    "$cli" modules enable "$app"
    "$cli" scope set "$app" system/0
fi
exit 0
