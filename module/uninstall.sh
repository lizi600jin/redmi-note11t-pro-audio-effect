#!/system/bin/sh
# 卸载时安全停止常驻进程、卸载原生 HIDL 挂载并清理配置目录

for f in $(grep -la '^app_process' /proc/[0-9]*/cmdline 2>/dev/null | xargs -r grep -la 'DynEqService' 2>/dev/null); do
  p=${f#/proc/}; p=${p%/cmdline}
  kill "$p" 2>/dev/null
done
sleep 1
for f in $(grep -la '^app_process' /proc/[0-9]*/cmdline 2>/dev/null | xargs -r grep -la 'DynEqService' 2>/dev/null); do
  p=${f#/proc/}; p=${p%/cmdline}
  kill -9 "$p" 2>/dev/null
done

if command -v nsenter >/dev/null 2>&1; then
  nsenter -t 1 -m -- /system/bin/sh -c 'umount -l /vendor/etc/dolby/dax-default.xml /odm/etc/dolby/dax-default.xml /vendor/etc/audio_effects.xml /odm/etc/audio_effects.xml /vendor/lib64/soundfx /dev/xaga_spkeq_stage 2>/dev/null || true'
else
  umount -l /vendor/etc/dolby/dax-default.xml /odm/etc/dolby/dax-default.xml /vendor/etc/audio_effects.xml /odm/etc/audio_effects.xml /vendor/lib64/soundfx /dev/xaga_spkeq_stage 2>/dev/null || true
fi

rm -rf /data/adb/xaga-spk-eq
rm -f /data/vendor/audiohal/spkeq_params.bin /data/vendor/audiohal/spkeq_params.bin.tmp*
rm -f /data/local/tmp/xaga_spkeq.out
