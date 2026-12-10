#!/system/bin/sh
# ==============================================================================
# KernelSU 模块卡片「执行」按钮 = 模块总开关（开 ↔ 关，一键对比原厂杜比）
# ==============================================================================
D=/data/adb/xaga-spk-eq
MODDIR=${0%/*}
OFF=$D/off
LOG=$D/service.log
LOCK=$D/.action.lock

mkdir -p "$D"

if ! mkdir "$LOCK" 2>/dev/null; then
  if [ -d "$LOCK" ] && [ -n "$(find "$LOCK" -maxdepth 0 -mmin +0.5 2>/dev/null)" ]; then
    rm -rf "$LOCK"
    mkdir "$LOCK" 2>/dev/null
  fi
  if [ -d "$LOCK" ]; then
    echo "! 上一次操作还没结束，请稍等 1 秒再点"
    exit 1
  fi
fi
trap 'rm -rf "$LOCK"' EXIT INT TERM

eq_pids() {
  grep -la '^app_process' /proc/[0-9]*/cmdline 2>/dev/null \
    | xargs -r grep -la 'DynEqService' 2>/dev/null \
    | while read -r f; do
        p=${f#/proc/}; echo "${p%/cmdline}"
      done
}

ensure_running() {
  [ -n "$(eq_pids)" ] && return 0
  echo "  (服务未运行，正在拉起 xaga 音效引擎)"
  cd "$D" 2>/dev/null || return 1
  nohup sh -c "CLASSPATH=$MODDIR/spk-eq.dex app_process /system/bin DynEqService" \
    > /data/local/tmp/xaga_spkeq.out 2>&1 < /dev/null &
  sleep 3
  [ -n "$(eq_pids)" ]
}

log_after() {
  [ -f "$LOG" ] || { echo ""; return; }
  tail -c +"$(( $1 + 1 ))" "$LOG" 2>/dev/null
}

wait_any() {
  base=$1
  i=0
  while [ $i -lt 8 ]; do
    sleep 1
    hit=$(log_after "$base" | grep -E "APPLY|UPDATE|BYPASS" | tail -1)
    [ -n "$hit" ] && return 0
    i=$((i+1))
  done
  echo "  (8 秒内未等到服务响应，可能服务已卡死)"
  return 1
}

ensure_running || { echo "! 服务启动失败"; cat /data/local/tmp/xaga_spkeq.out 2>/dev/null; exit 1; }
BASE=$(wc -c < "$LOG" 2>/dev/null || echo 0)
BASE=$((BASE + 0))

if [ -f "$OFF" ]; then
  WANT=on
  echo "--- 模块当前【关闭】 → 正在开启 ---"
  rm -f "$OFF"
else
  WANT=off
  echo "--- 模块当前【开启】 → 正在关闭 ---"
  : > "$OFF"
fi

wait_any "$BASE"
LAST=$(tail -1 "$LOG" 2>/dev/null)
NEW=$(log_after "$BASE" | grep -E "APPLY|UPDATE|BYPASS" | tail -1)
[ -n "$NEW" ] && echo "  $NEW"

OK=1
if [ "$WANT" = "on" ]; then
  [ -f "$OFF" ] && OK=0
else
  [ -f "$OFF" ] || OK=0
fi
[ -n "$(eq_pids)" ] || OK=0

if [ "$WANT" = "on" ]; then
  case "$NEW" in
    *BYPASS*)
      case "$NEW" in
        *"总开关"*) OK=0;;
        *"非扬声器"*) echo "  提示：当前输出不是内置扬声器，已保持旁路（拔掉耳机自动恢复）";;
      esac;;
  esac
else
  case "$NEW" in
    *BYPASS*) :;;
    *) OK=0;;
  esac
fi

echo
if [ "$WANT" = "on" ]; then
  if [ $OK -eq 1 ]; then
    echo "✓ 模块已开启（xaga 1012H+1216 杜比串联引擎生效中）"
  else
    echo "✗ 开启失败，模块仍是关闭状态"
    echo "  最后一行日志：$LAST"
  fi
else
  if [ $OK -eq 1 ]; then
    echo "✓ 模块已关闭（恢复原厂杜比直出听感）"
  else
    echo "✗ 关闭失败，模块仍在生效"
    echo "  最后一行日志：$LAST"
  fi
fi
