#!/system/bin/sh
# ==============================================================================
# post-fs-data: 在 MediaTek audio-hal 启动前于全局命名空间无损挂载原生 64 位 HIDL 引擎
# 串联在原厂杜比 DAP (insert first) 之后 (insert last)，绝不修改 /vendor 分区
# ==============================================================================
MODDIR="${0%/*}"
SO_SRC="$MODDIR/lib64/libspkeq.so"
D="/data/adb/xaga-spk-eq"
LOG="$D/native_mount.log"
PENDING="$D/native_boot_pending"
DISABLED="$D/native_disabled"
EC="$D/engine.conf"
STAGE="/dev/xaga_spkeq_stage"
XML_ORIG="/vendor/etc/audio_effects.xml"
[ -f "$XML_ORIG" ] || [ ! -f "/odm/etc/audio_effects.xml" ] || XML_ORIG="/odm/etc/audio_effects.xml"
FX_DIR="/vendor/lib64/soundfx"
DAX_ORIG="/vendor/etc/dolby/dax-default.xml"
[ -f "$DAX_ORIG" ] || [ ! -f "/odm/etc/dolby/dax-default.xml" ] || DAX_ORIG="/odm/etc/dolby/dax-default.xml"
DAX_ENH_SRC="$MODDIR/dax-default-enhanced.xml"
DAX_EXPECTED_SHA="62d55d87e0666d77b0a8ad619af5ca0bbd4a34a9e706322764e7eb78cbd2cb01"
BASELINE_CONF="$D/baseline.conf"

# 仅当当前 mount namespace 与 PID 1 不一致时才切换（兼容 Toybox 0.8.9 nsenter 语法差异）
SELF_NS="$(readlink /proc/self/ns/mnt 2>/dev/null || true)"
PID1_NS="$(readlink /proc/1/ns/mnt 2>/dev/null || true)"
if [ "$SPKEQ_IN_NS" != "1" ] && [ -n "$SELF_NS" ] && [ -n "$PID1_NS" ] && [ "$SELF_NS" != "$PID1_NS" ] && command -v nsenter >/dev/null 2>&1; then
  export SPKEQ_IN_NS=1
  if nsenter -t1 -m -- /system/bin/sh "$0" >/dev/null 2>&1; then
    exit 0
  fi
fi

mkdir -p "$D" 2>/dev/null
log() { echo "$(date '+%m-%d %H:%M:%S' 2>/dev/null || echo boot)  $*" >> "$LOG" 2>/dev/null; }

if [ -f "$LOG" ] && [ "$(wc -c < "$LOG" 2>/dev/null || echo 0)" -gt 16384 ]; then
  tail -n 60 "$LOG" > "$LOG.tmp" 2>/dev/null && mv -f "$LOG.tmp" "$LOG" 2>/dev/null
fi

if [ ! -f "$SO_SRC" ]; then
  log "SKIP: missing $SO_SRC"
  exit 0
fi

# 0) 机型自检 + 杜比 dax-default.xml 基线自检（xaga 家族匹配指纹或 DAX3 v3 均放行；非 xaga 不盲套 xaga 扬声器曲线）
umount -l "$DAX_ORIG" 2>/dev/null || true
SDK_VER="$(getprop ro.build.version.sdk 2>/dev/null | tr -dc '0-9')"
[ -n "$SDK_VER" ] || SDK_VER="0"
DEV_CODENAME="$(getprop ro.product.device 2>/dev/null | tr 'A-Z' 'a-z' | tr -dc 'a-z0-9_-')"
[ -n "$DEV_CODENAME" ] || DEV_CODENAME="$(getprop ro.product.vendor.device 2>/dev/null | tr 'A-Z' 'a-z' | tr -dc 'a-z0-9_-')"
[ -n "$DEV_CODENAME" ] || DEV_CODENAME="unknown"
IS_XAGA=0
case "$DEV_CODENAME" in
  xaga|xagapro|xagain) IS_XAGA=1 ;;
esac
DAX_SHA=""
BASELINE_STATUS="missing"
if [ -f "$DAX_ORIG" ]; then
  DAX_SHA="$(sha256sum "$DAX_ORIG" 2>/dev/null | awk '{print $1}')"
  if [ "$DAX_SHA" = "$DAX_EXPECTED_SHA" ]; then
    if [ "$SDK_VER" = "34" ]; then
      BASELINE_STATUS="ok"
    else
      BASELINE_STATUS="ok_sdk_diff"
    fi
  elif [ "$IS_XAGA" -ne 1 ]; then
    BASELINE_STATUS="non_xaga"
  elif grep -q '<device_data' "$DAX_ORIG" 2>/dev/null && grep -Eq 'format_version[^>]*major="3"' "$DAX_ORIG" 2>/dev/null; then
    BASELINE_STATUS="compat"
  else
    BASELINE_STATUS="changed"
  fi
fi
DAX_ENH_ENABLED=1
if [ -f "$EC" ]; then
  de=$(awk -F '=' '/^[[:space:]]*dax_enhance[[:space:]]*=/{ v=$2; gsub(/[[:space:]\r]/, "", v); print tolower(v) }' "$EC" 2>/dev/null | tail -n 1)
  if [ "$de" = "0" ] || [ "$de" = "false" ] || [ "$de" = "off" ]; then
    DAX_ENH_ENABLED=0
  fi
fi
DAX_MOUNTED=0
write_baseline_conf() {
  cat > "$BASELINE_CONF.tmp" <<EOF
baseline_status=$BASELINE_STATUS
baseline_sdk=$SDK_VER
baseline_sha256=$DAX_SHA
expected_sha256=$DAX_EXPECTED_SHA
dax_enhanced=$DAX_MOUNTED
device_codename=$DEV_CODENAME
is_xaga=$IS_XAGA
EOF
  chmod 644 "$BASELINE_CONF.tmp" 2>/dev/null
  mv -f "$BASELINE_CONF.tmp" "$BASELINE_CONF" 2>/dev/null
}
write_baseline_conf
log "BASELINE: dev=$DEV_CODENAME is_xaga=$IS_XAGA status=$BASELINE_STATUS sdk=$SDK_VER sha=${DAX_SHA:-none} dax_enhance_cfg=$DAX_ENH_ENABLED"

if [ ! -f "$XML_ORIG" ] || [ ! -d "$FX_DIR" ]; then
  log "SKIP: missing $XML_ORIG or $FX_DIR"
  exit 0
fi

if [ -f "$DISABLED" ]; then
  log "SKIP: native fuse disabled ($DISABLED exists)"
  exit 0
fi

if [ -f "$EC" ]; then
  emode=$(awk -F '=' '/^[[:space:]]*engine_mode[[:space:]]*=/{ v=$2; gsub(/[[:space:]\r]/, "", v); print tolower(v) }' "$EC" 2>/dev/null | tail -n 1)
  if [ "$emode" = "fft" ]; then
    log "SKIP: engine_mode=fft configured"
    exit 0
  fi
fi

# 2-strike 开机熔断计数（service.sh 确认 audio-hal 与 audioserver 稳定存活后清除）
if [ "$SPKEQ_LIVE_MOUNT" != "1" ]; then
  cnt=0
  [ -f "$PENDING" ] && cnt=$(tr -dc '0-9' < "$PENDING" 2>/dev/null)
  [ -n "$cnt" ] || cnt=0
  if [ "$cnt" -ge 2 ]; then
    printf 'fused_after_%s_incomplete_boots\n' "$cnt" > "$DISABLED" 2>/dev/null
    rm -f "$PENDING" 2>/dev/null
    log "FUSE TRIPPED: $cnt consecutive incomplete boots -> fallback to compat_fft"
    exit 0
  fi
  printf '%s\n' "$((cnt + 1))" > "$PENDING" 2>/dev/null
  sync 2>/dev/null
fi

# 准备独立 tmpfs 暂存目录
umount -l "$XML_ORIG" 2>/dev/null || true
umount -l "$FX_DIR" 2>/dev/null || true
umount -l "$STAGE" 2>/dev/null || true
rm -rf "$STAGE" 2>/dev/null
mkdir -p "$STAGE" 2>/dev/null
mount -t tmpfs -o size=16M,mode=0755 tmpfs "$STAGE" 2>/dev/null || {
  log "FAIL: tmpfs mount on $STAGE"
  exit 0
}
mkdir -p "$STAGE/so" 2>/dev/null
cp -f "$SO_SRC" "$STAGE/so/libspkeq.so" 2>/dev/null || {
  log "FAIL: copy libspkeq.so"
  umount -l "$STAGE" 2>/dev/null || true
  exit 0
}
chown 0:0 "$STAGE/so" "$STAGE/so/libspkeq.so" 2>/dev/null
chmod 0755 "$STAGE/so" 2>/dev/null
chmod 0644 "$STAGE/so/libspkeq.so" 2>/dev/null
chcon u:object_r:vendor_file:s0 "$STAGE/so" "$STAGE/so/libspkeq.so" 2>/dev/null || true

# 1) 挂载 /vendor/lib64/soundfx（优先只读 overlay，失败则回退 tmpfs 逐文件 bind 镜像）
FX_MOUNTED=0
if mount -t overlay overlay -o "ro,lowerdir=$STAGE/so:$FX_DIR" "$FX_DIR" 2>/dev/null; then
  FX_MOUNTED=1
  log "OK: overlay mounted on $FX_DIR"
else
  mkdir -p "$STAGE/mirror" 2>/dev/null
  cp -f "$FX_DIR"/*.so "$STAGE/mirror/" 2>/dev/null
  cp -f "$SO_SRC" "$STAGE/mirror/libspkeq.so" 2>/dev/null
  chown 0:0 "$STAGE/mirror" "$STAGE/mirror"/*.so 2>/dev/null
  chmod 0755 "$STAGE/mirror" 2>/dev/null
  chmod 0644 "$STAGE/mirror"/*.so 2>/dev/null
  chcon u:object_r:vendor_file:s0 "$STAGE/mirror" "$STAGE/mirror"/*.so 2>/dev/null || true
  so_cnt=$(ls "$STAGE/mirror"/*.so 2>/dev/null | wc -l | tr -dc '0-9')
  if [ "${so_cnt:-0}" -ge 2 ] && [ -s "$STAGE/mirror/libspkeq.so" ] && mount --bind "$STAGE/mirror" "$FX_DIR" 2>/dev/null; then
    FX_MOUNTED=1
    log "OK: tmpfs-mirror mounted on $FX_DIR (so_cnt=$so_cnt)"
  fi
fi

if [ "$FX_MOUNTED" -ne 1 ] || [ ! -f "$FX_DIR/libspkeq.so" ]; then
  log "FAIL: could not expose libspkeq.so in $FX_DIR"
  umount -l "$FX_DIR" 2>/dev/null || true
  umount -l "$STAGE" 2>/dev/null || true
  exit 0
fi

# 2) 动态基于原厂 /vendor/etc/audio_effects.xml 注入 spkeq_native 声明（保留原厂 DAP/MiSound）
XML_NEW="$STAGE/audio_effects.xml"
awk '
  /<\/libraries>/ && !lib_done {
    print "        <library name=\"spkeq_native\" path=\"libspkeq.so\"/>"
    lib_done = 1
  }
  /<\/effects>/ && !eff_done {
    print "        <effect name=\"spkeq_native\" library=\"spkeq_native\" uuid=\"e5a71401-5b2e-11ef-8a01-0242ac130003\"/>"
    eff_done = 1
  }
  { print }
' "$XML_ORIG" > "$XML_NEW" 2>/dev/null

orig_sz=$(wc -c < "$XML_ORIG" 2>/dev/null || echo 0)
new_sz=$(wc -c < "$XML_NEW" 2>/dev/null || echo 0)
if [ "$new_sz" -le "$orig_sz" ] \
   || ! grep -q 'libspkeq.so' "$XML_NEW" 2>/dev/null \
   || ! grep -q 'e5a71401-5b2e-11ef-8a01-0242ac130003' "$XML_NEW" 2>/dev/null \
   || ! grep -q '</audio_effects_conf>' "$XML_NEW" 2>/dev/null; then
  log "FAIL: XML patch sanity check failed (orig=$orig_sz new=$new_sz)"
  umount -l "$FX_DIR" 2>/dev/null || true
  umount -l "$STAGE" 2>/dev/null || true
  exit 0
fi

chown 0:0 "$XML_NEW" 2>/dev/null
chmod 0644 "$XML_NEW" 2>/dev/null
chcon u:object_r:vendor_configs_file:s0 "$XML_NEW" 2>/dev/null || true

if mount --bind "$XML_NEW" "$XML_ORIG" 2>/dev/null; then
  printf '1\n' > "$STAGE/mounted" 2>/dev/null
  log "OK: native HIDL config bound on $XML_ORIG (orig=$orig_sz new=$new_sz)"
else
  log "FAIL: mount --bind on $XML_ORIG"
  umount -l "$FX_DIR" 2>/dev/null || true
  umount -l "$STAGE" 2>/dev/null || true
  exit 0
fi

# 3) 无损挂载外放增强版 dax-default.xml（A14 原厂匹配、跨版本原厂 vendor 或合法 DAX3 v3 官改/移植包均放行；蓝牙/耳机原厂不动）
if { [ "$BASELINE_STATUS" = "ok" ] || [ "$BASELINE_STATUS" = "ok_sdk_diff" ] || [ "$BASELINE_STATUS" = "compat" ]; } && [ "$DAX_ENH_ENABLED" -eq 1 ] && [ -s "$DAX_ENH_SRC" ]; then
  DAX_NEW="$STAGE/dax-default.xml"
  if cp -f "$DAX_ENH_SRC" "$DAX_NEW" 2>/dev/null; then
    chown 0:0 "$DAX_NEW" 2>/dev/null
    chmod 0644 "$DAX_NEW" 2>/dev/null
    chcon u:object_r:vendor_configs_file:s0 "$DAX_NEW" 2>/dev/null || true
    # 设置固定新时间戳（区别于原厂 2009-01-01），确保 dms 检测到签名更新并平滑刷新 dax_sqlite3.db
    touch -d "2026-12-10 00:00:00" "$DAX_NEW" 2>/dev/null || touch "$DAX_NEW" 2>/dev/null || true
    if mount --bind "$DAX_NEW" "$DAX_ORIG" 2>/dev/null; then
      DAX_MOUNTED=1
      write_baseline_conf
      log "OK: enhanced dax-default.xml bound on $DAX_ORIG (speaker-only)"
    else
      log "WARN: mount --bind on $DAX_ORIG failed (continuing with stock dax-default.xml)"
    fi
  fi
fi

exit 0
