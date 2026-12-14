#!/system/bin/sh
MODDIR=${0%/*}
restorecon -RF "$MODDIR" 2>/dev/null || true
exit 0
