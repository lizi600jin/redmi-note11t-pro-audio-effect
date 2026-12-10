#!/system/bin/sh
# ==============================================================================
# 开机自启：Redmi Note 11T Pro (xaga) 扬声器音效 v1.1 常驻服务 + 原生 HIDL 健康检查
# ==============================================================================
MODDIR=${0%/*}
D=/data/adb/xaga-spk-eq
LOG=$D/boot.log
PENDING=$D/native_boot_pending
DISABLED=$D/native_disabled
STAGE=/dev/xaga_spkeq_stage
mkdir -p "$D"

log() { echo "$(date '+%m-%d %H:%M:%S')  $*" >> "$LOG"; }

eq_pids() {
  grep -la '^app_process' /proc/[0-9]*/cmdline 2>/dev/null \
    | xargs -r grep -la 'DynEqService' 2>/dev/null \
    | while read -r f; do
        p=${f#/proc/}; echo "${p%/cmdline}"
      done
}

hal_pid() {
  for name in \
    android.hardware.audio.service.mediatek \
    android.hardware.audio.service-aidl.mediatek \
    android.hardware.audio.service \
    android.hardware.audio.service-aidl; do
    p=$(pidof "$name" 2>/dev/null)
    [ -n "$p" ] && { echo "$p"; return 0; }
  done
  for f in /proc/[0-9]*/cmdline; do
    [ -r "$f" ] || continue
    cmd=$(tr '\0' ' ' < "$f" 2>/dev/null)
    case "$cmd" in
      *android.hardware.audio*service*|*vendor.audio-hal*)
        p=${f#/proc/}; echo "${p%/cmdline}"; return 0 ;;
    esac
  done
  return 1
}

if [ -f "$LOG" ] && [ "$(wc -c < "$LOG" 2>/dev/null || echo 0)" -gt 32768 ]; then
  tail -n 120 "$LOG" > "$LOG.tmp" && mv -f "$LOG.tmp" "$LOG"
fi

log "=== xaga 扬声器音效 v1.1 启动 ==="

# 等 boot_completed（最多 120 秒）
i=0
while [ "$(getprop sys.boot_completed)" != "1" ] && [ $i -lt 120 ]; do
  sleep 1; i=$((i+1))
done
log "boot_completed 就绪（${i}s）"

# 等待 audioserver 与 MediaTek audio-hal 就绪
j=0
while [ -z "$(pidof audioserver 2>/dev/null)" ] && [ $j -lt 30 ]; do
  sleep 1; j=$((j+1))
done
h1=$(hal_pid)
a1=$(pidof audioserver 2>/dev/null)
sleep 10
h2=$(hal_pid)
a2=$(pidof audioserver 2>/dev/null)

# 原生引擎挂载健康校验：若音频 HAL 或 audioserver 崩溃重启，自动卸载并熔断回退 compat_fft
# 兼容第三方/官改 ROM 不同的 Audio HAL 进程名：只要 audioserver 稳定且已检出的 HAL 未重启即放行
if [ -f "$PENDING" ]; then
  if [ -n "$a1" ] && [ "$a1" = "$a2" ] && { [ -z "$h1" ] || [ "$h1" = "$h2" ]; }; then
    rm -f "$PENDING"
    log "原生引擎健康检查通过 (audiohal=${h2:-n/a} audioserver=$a2)，已清除熔断计数"
  else
    log "WARN: 音频服务不稳定 (hal:$h1->$h2 as:$a1->$a2)，卸载原生挂载并触发熔断回退"
    printf 'fused_hal_unstable\n' > "$DISABLED"
    rm -f "$PENDING"
    if command -v nsenter >/dev/null 2>&1; then
      nsenter -t 1 -m -- /system/bin/sh -c 'umount -l /vendor/etc/dolby/dax-default.xml /odm/etc/dolby/dax-default.xml /vendor/etc/audio_effects.xml /odm/etc/audio_effects.xml /vendor/etc/audio_policy_configuration.xml /odm/etc/audio_policy_configuration.xml /vendor/etc/primary_audio_policy_configuration.xml /odm/etc/primary_audio_policy_configuration.xml /vendor/lib64/soundfx 2>/dev/null || true'
    else
      umount -l /vendor/etc/dolby/dax-default.xml /odm/etc/dolby/dax-default.xml /vendor/etc/audio_effects.xml /odm/etc/audio_effects.xml /vendor/etc/audio_policy_configuration.xml /odm/etc/audio_policy_configuration.xml /vendor/etc/primary_audio_policy_configuration.xml /odm/etc/primary_audio_policy_configuration.xml /vendor/lib64/soundfx 2>/dev/null || true
    fi
    rm -f "$STAGE/mounted" 2>/dev/null
    stop vendor.audio-hal 2>/dev/null || true
    start vendor.audio-hal 2>/dev/null || true
    sleep 5
  fi
fi

if [ -f "$D/off" ]; then
  log "总开关=关（$D/off 存在），本次开机不启动服务"
  exit 0
fi

# 清理残留实例
for round in 1 2 3; do
  pids=$(eq_pids)
  [ -z "$pids" ] && break
  for p in $pids; do
    kill -9 "$p" 2>/dev/null && log "清理旧实例 pid=$p"
  done
  sleep 1
done

cd "$D" || { log "ERROR: 无法进入 $D"; exit 1; }
nohup sh -c "CLASSPATH=$MODDIR/spk-eq.dex app_process /system/bin DynEqService" \
  > /data/local/tmp/xaga_spkeq.out 2>&1 < /dev/null &
log "服务已拉起 pid=$!"

sleep 3
if [ -n "$(eq_pids)" ]; then
  log "确认存活 OK (pid=$(eq_pids | tr '\n' ' '))"
else
  log "ERROR: 服务没起来"
  cat /data/local/tmp/xaga_spkeq.out >> "$LOG" 2>/dev/null
fi
