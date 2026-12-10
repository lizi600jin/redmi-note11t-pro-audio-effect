#!/system/bin/sh
# ==============================================================================
# 安装脚本（KernelSU / Magisk 刷入时执行一次）
# ==============================================================================
SKIPUNZIP=0

ui_print " "
ui_print "━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━"
ui_print "  Redmi Note 11T Pro (xaga) 扬声器音效 · v1.3"
ui_print "  1012H 顶扬 + 1216 底扬 · 杜比外放/耳机双场景精校"
ui_print "━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━"
ui_print " "

DEV_CODE="$(getprop ro.product.device 2>/dev/null | tr 'A-Z' 'a-z' | tr -dc 'a-z0-9_-')"
[ -n "$DEV_CODE" ] || DEV_CODE="$(getprop ro.product.vendor.device 2>/dev/null | tr 'A-Z' 'a-z' | tr -dc 'a-z0-9_-')"
IS_XAGA=0
case "$DEV_CODE" in
  xaga|xagapro|xagain) IS_XAGA=1 ;;
esac
if [ "$IS_XAGA" -eq 1 ]; then
  ui_print "  ✓ 机型自检通过：$DEV_CODE（xaga 原生精准适配）"
else
  ui_print "  ⚠ 检测到当前设备为 ${DEV_CODE:-unknown}（非 xaga 机型）"
  ui_print "    本模块扬声器声学校准按 xaga 腔体实测定制，音效不一定适配本机"
  ui_print "    已自动切至通用兼容模式（保留 1.5ms 自研引擎、自定义 PEQ 与杜比总控）"
fi

if [ ! -f "$MODPATH/spk-eq.dex" ] || [ ! -f "$MODPATH/bin/spkeq" ]; then
  ui_print "  ✗ 安装包不完整，已终止刷入"
  abort "! 安装包校验失败"
fi
if [ -f "$MODPATH/lib64/libspkeq.so" ]; then
  ui_print "  ✓ 原生 64 位 HIDL 时域低延迟引擎 + 调音台校验通过"
else
  ui_print "  ✓ 兼容音效引擎 + 调音台校验通过"
fi

CONF_DIR=/data/adb/xaga-spk-eq
mkdir -p "$CONF_DIR"

# 刷入新版本时清除旧熔断计数
rm -f "$CONF_DIR/native_boot_pending" "$CONF_DIR/native_disabled"

if [ ! -f "$CONF_DIR/engine.conf" ]; then
  DEF_PRESET="dolby_plus"
  DEF_ASYM="1"
  if [ "$IS_XAGA" -ne 1 ]; then
    DEF_PRESET="balanced"
    DEF_ASYM="0"
  fi
  cat > "$CONF_DIR/engine.conf" <<EOF
# Redmi Note 11T Pro (xaga) 扬声器音效 v1.3 配置（修改后实时无爆音生效，推荐在 WebUI 中调整）
# 底层引擎: auto=原生低延迟优先(1.5ms，串联于原厂杜比 DAP 之后) | fft=兼容模式
engine_mode=auto

# 预设: dolby_plus(杜比精校·默认) | balanced(均衡自然) | bass(澎湃低音) | punch(高能饱满) | vocal(清澈人声) | custom | slot:s<N>
preset=$DEF_PRESET

# 听感响度增强: 0=柔和自然 | 1=标准增强(默认) | 2=强劲饱满
drive=1

# 虚拟低音强度（0..100%，原生引擎偏向 1216 大底扬投放，协同杜比建议 15-35%）
vbass=20

# 横屏立体声拓宽（0..100%，原生引擎生效，竖屏自动收回）
width=50

# 人声分离与防刺耳: 1=开 | 0=关
mbc=1

# 动态风格: standard(标准) | night(夜间均衡) | cinema(影院对白)
mbc_mode=standard

# 智能音量补偿（小音量补厚 + 大音量防破音）: 1=开 | 0=关
vol_adapt=1

# 1012H/1216 非对称声场校准（xaga 实测精校 + 跟随屏幕旋转；非 xaga 默认关闭）: 1=开 | 0=关
asym=$DEF_ASYM

# 竖屏/横屏双扬微调平衡（-3.0 .. +3.0 dB）
bal_port=0.0
bal_land=0.0

# 1216 底扬高通截止频率 Hz（1012H 顶扬自动执行 230Hz 独立保护高通）: 0=关 | 60..180(默认110)
hpf_hz=110

# 兼容模式延迟与解析: 10=低延迟 | 20=均衡推荐 | 40=高解析（原生引擎固定 1.5ms）
frame_ms=20

# xaga 双 TFA9874 保持原厂安全寄存（固定 0）
pa_drive=0

# 传统 conf 曲线平滑开关: 1=开 | 0=关
smooth_custom=1

# 应用专属音效自动切换: 1=开 | 0=关
app_auto=1

# 通知栏实时状态常驻显示: 1=开 | 0=关
notify_status=1

# 无损挂载外放增强版 dax-default.xml（仅改扬声器，蓝牙/耳机原厂不动，重启生效）: 1=开 | 0=关
dax_enhance=1

# 外放 / 蓝牙与有线耳机杜比双场景独立记忆自动切换: 1=开 | 0=关
dolby_scene_auto=1

# 三频快捷微调（-6.0 .. +6.0 dB）
bass_trim=0.0
mid_trim=0.0
treble_trim=0.0

# 限幅防削波: auto=智能防破音(推荐)
limiter=auto
EOF
  if [ "$IS_XAGA" -eq 1 ]; then
    ui_print "  ✓ 已初始化默认配置（杜比精校 dolby_plus · 1012H+1216 非对称校准）"
  else
    ui_print "  ✓ 已初始化通用兼容配置（均衡自然 balanced · 已关闭 xaga 专属腔体补偿）"
  fi
else
  ui_print "  ✓ 检测到已有配置，已完整保留你的设置、槽位与应用规则"
fi

if [ ! -f "$CONF_DIR/conf" ]; then
  cat > "$CONF_DIR/conf" <<'CONFEOF'
180:2.2:1.10:PK
580:2.6:1.05:PK
1800:1.2:1.30:PK
3180:-1.8:2.20:PK
5600:1.4:1.60:PK
9200:2.2:1.35:PK
13500:0.8:1.20:HS
CONFEOF
  ui_print "  ✓ 已写入全频自定义初始曲线"
else
  ui_print "  ✓ 检测到已有自定义曲线，保留不覆盖"
fi

[ -f "$CONF_DIR/mbc" ] || : > "$CONF_DIR/mbc"
[ -f "$CONF_DIR/limiter" ] || printf 'auto\n' > "$CONF_DIR/limiter"

set_perm_recursive "$MODPATH" 0 0 0755 0644
set_perm "$MODPATH/post-fs-data.sh" 0 0 0755
set_perm "$MODPATH/service.sh" 0 0 0755
set_perm "$MODPATH/action.sh" 0 0 0755
set_perm "$MODPATH/uninstall.sh" 0 0 0755
set_perm "$MODPATH/bin/spkeq" 0 0 0755
for f in engine.conf conf mbc limiter; do
  [ -f "$CONF_DIR/$f" ] && chmod 644 "$CONF_DIR/$f"
done

ui_print " "
ui_print "  ✦ 刷入完成！重启手机即可启用原生 1.5 ms HIDL 时域引擎"
ui_print "  ✦ 串联架构：原厂杜比 DAP (first) → SpkEq Native IIR (last)"
ui_print "  ✦ 专属校准：1012H 顶扬独立高通/陷波 + 1216 底扬低频协同"
ui_print " "
