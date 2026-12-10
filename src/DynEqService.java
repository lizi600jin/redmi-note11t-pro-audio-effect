import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.media.audiofx.AudioEffect;
import android.media.audiofx.DynamicsProcessing;
import android.os.FileObserver;
import java.io.*;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileLock;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.Collator;
import java.util.*;

/**
 * DynEqService v1.0 —— Redmi Note 11T Pro (xaga) 扬声器音效引擎
 *
 * 完整信号链（串联于官方杜比 DAP 之后，原生 1.5 ms 时域 IIR / 兼容 FFT 双引擎）：
 *   InputGain（软推力 & 动态余量 & 横竖屏灵敏度平衡）
 *     -> PreEq（上扬 1012H 230Hz / 下扬 1216 110Hz 非对称高通 + 双麦实测校准 + 竖屏杜比基线补偿）
 *     -> MBC（5 段软拐点多段压缩：对齐 260 / 880 / 2950 / 6400 Hz，动态压制 1012H 3.15kHz 尖峰与齿音）
 *     -> PostEq（5 套内置预设 + 多槽位自定义 PEQ + 15 级音量平滑自适应 + 三频快调）
 *     -> Linked Limiter（立体声联动 + 1012H/1216 非对称安全限幅防削波）
 *     -> OutputGain（AudioFlinger 自动接管系统媒体音量）
 *
 * 硬件功放层（xaga 专属只读遥测，零寄存器写入）：
 *   双 NXP/Goodix TFA9874 (i2c 6-0034 / 6-0035) 保持 100% 原厂保护与驱动，
 *   仅通过 tinymix 只读采集 Profile / 原厂标定阻抗 (Re0) / 算法保护状态与电池电压。
 */
public class DynEqService {

    static final String VERSION = "v1.3.0";
    static final int SESSION = 0;
    static final int CHANNELS = 2;
    static final int MAX_CUSTOM_POINTS = 256;
    static final int MAX_ENGINE_BANDS = 256;

    static final UUID NATIVE_TYPE_UUID = UUID.fromString("e5a71400-5b2e-11ef-8a01-0242ac130003");
    static final UUID NATIVE_IMPL_UUID = UUID.fromString("e5a71401-5b2e-11ef-8a01-0242ac130003");
    static final String NATIVE_PARAMS_PATH = "/data/vendor/audiohal/spkeq_params.bin";
    static final int NATIVE_PARAM_BYTES = 1276;
    static final int NATIVE_MAX_BIQUADS = 32;
    static final int NATIVE_MAX_MBC = 5;

    static final String DIR = "/data/adb/xaga-spk-eq";
    static final String ENGINE_CONF = DIR + "/engine.conf";
    static final String BASELINE_CONF = DIR + "/baseline.conf";
    static final String DOLBY_CMD = DIR + "/dolby_cmd";
    static final String DOLBY_SCENES_CONF = DIR + "/dolby_scenes.conf";
    static final String CONF = DIR + "/conf";
    static final String HP_EQ_CONF = DIR + "/hp_eq.conf";
    static final String SLOTS_DIR = DIR + "/slots";
    static final String APP_RULES_CONF = DIR + "/app_rules.conf";
    static final String APPS_CACHE_JSON = DIR + "/apps_cache.json";
    static final String MBC_CONF = DIR + "/mbc";
    static final String LIM_CONF = DIR + "/limiter";
    static final String ALL_DEVICES_FLAG = DIR + "/all_devices";
    static final String OFF_FLAG = DIR + "/off";
    static final String PA_RESET_FLAG = DIR + "/pa_reset_watchdog";
    static final String NATIVE_DISABLED_FLAG = DIR + "/native_disabled";
    static final String STATUS_JSON = DIR + "/status.json";
    static final String LOG = DIR + "/service.log";
    static final String LOCK = DIR + "/service.lock";
    static final long APP_HOLDOVER_MS = 3000L;
    static final long APPS_CACHE_TTL_MS = 24L * 3600L * 1000L;

    static final long MAX_LOG_BYTES = 64 * 1024;
    static final int KEEP_LOG_BYTES = 32 * 1024;

    static final int TYPE_BUILTIN_SPEAKER = 2;
    static final int TYPE_BUILTIN_SPEAKER_SAFE = 24;
    static final int AUDIO_MODE_NORMAL = 0;
    static final int AUDIO_MODE_RINGTONE = 1;
    static final int AUDIO_MODE_IN_CALL = 2;
    static final int AUDIO_MODE_IN_COMMUNICATION = 3;

    // -------------------------------------------------------------------------
    // 日志（带自动轮转，防止长期运行无限膨胀）
    // -------------------------------------------------------------------------
    static boolean logToFile = true;
    static boolean quietStdout = false;

    static synchronized void log(String s) {
        String line = new java.text.SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date()) + "  " + s;
        if (!quietStdout) System.out.println(line);
        if (!logToFile) return;
        try {
            File f = new File(LOG);
            if (f.exists() && f.length() > MAX_LOG_BYTES) {
                byte[] all = Files.readAllBytes(f.toPath());
                int start = Math.max(0, all.length - KEEP_LOG_BYTES);
                while (start < all.length && all[start] != '\n') start++;
                if (start < all.length) start++;
                try (FileOutputStream fos = new FileOutputStream(f, false)) {
                    fos.write(all, start, all.length - start);
                }
            }
            try (FileWriter w = new FileWriter(f, true)) {
                w.write(line + "\n");
            }
        } catch (Throwable ignored) {}
    }

    // -------------------------------------------------------------------------
    // 单实例内核文件锁（kill -9 自动释放）
    // -------------------------------------------------------------------------
    static RandomAccessFile lockRaf = null;
    static FileLock lockObj = null;

    static boolean acquireLock() {
        try {
            new File(DIR).mkdirs();
            lockRaf = new RandomAccessFile(LOCK, "rw");
            lockObj = lockRaf.getChannel().tryLock();
            if (lockObj == null) {
                String other = "";
                try {
                    lockRaf.seek(0);
                    byte[] b = new byte[32];
                    int r = lockRaf.read(b);
                    if (r > 0) other = new String(b, 0, r, StandardCharsets.UTF_8).trim();
                } catch (Throwable ignored) {}
                log("已有实例在运行 (pid=" + (other.isEmpty() ? "?" : other) + ")，本进程退出");
                return false;
            }
            lockRaf.seek(0);
            lockRaf.setLength(0);
            lockRaf.write((android.os.Process.myPid() + "\n").getBytes(StandardCharsets.UTF_8));
            lockRaf.getChannel().force(true);
            return true;
        } catch (Throwable t) {
            log("lock 异常（降级无锁运行）: " + t.getClass().getSimpleName());
            return true;
        }
    }

    // -------------------------------------------------------------------------
    // 配置模型
    // -------------------------------------------------------------------------
    static boolean isValidSlotId(String id) {
        if (id == null || id.isEmpty() || id.length() > 24) return false;
        for (int i = 0; i < id.length(); i++) {
            char ch = id.charAt(i);
            boolean ok = (ch >= 'a' && ch <= 'z') || (ch >= 'A' && ch <= 'Z')
                    || (ch >= '0' && ch <= '9') || ch == '_' || ch == '-';
            if (!ok) return false;
        }
        return true;
    }

    static boolean isValidSlotPreset(String p) {
        return p != null && p.startsWith("slot:") && isValidSlotId(p.substring(5));
    }

    static boolean isBuiltinPreset(String p) {
        return "dolby_plus".equals(p) || "bass".equals(p) || "balanced".equals(p)
                || "punch".equals(p) || "vocal".equals(p);
    }

    static boolean isCustomPreset(String p) {
        return "custom".equals(p) || "hp_custom".equals(p) || isValidSlotPreset(p);
    }

    static boolean isValidPresetValue(String p) {
        return isBuiltinPreset(p) || "custom".equals(p) || isValidSlotPreset(p);
    }

    static boolean isValidAppTarget(String t) {
        return "bypass".equals(t) || isValidPresetValue(t);
    }

    static String resolveCustomEqPath(String preset) {
        if ("hp_custom".equals(preset)) return HP_EQ_CONF;
        if (isValidSlotPreset(preset)) {
            return SLOTS_DIR + "/" + preset.substring(5) + ".conf";
        }
        return CONF;
    }

    static String jsonEscape(String s) {
        if (s == null || s.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            switch (ch) {
                case '\\': sb.append("\\\\"); break;
                case '"':  sb.append("\\\""); break;
                case '\b': sb.append("\\b"); break;
                case '\f': sb.append("\\f"); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (ch < 0x20) {
                        sb.append(String.format(Locale.US, "\\u%04x", (int) ch));
                    } else {
                        sb.append(ch);
                    }
            }
        }
        return sb.toString();
    }

    static boolean isValidMbcMode(String m) {
        return "standard".equals(m) || "night".equals(m) || "cinema".equals(m);
    }

    static final class AppRule {
        final String pkg;
        final String target;   // k1_evo|bass|balanced|punch|vocal|custom|slot:<id>|bypass
        final int frameMs;     // 0=跟随全局, 10|20|40
        final String label;
        final int volPct;      // -1=跟随当前音量, 0..100=进入自动设定并在退出时恢复
        final String mbcMode;  // ""=跟随全局, standard|night|cinema
        final String btMode;   // ""=不干预, lowlat=蓝牙低延迟, hires=蓝牙高音质

        AppRule(String pkg, String target, int frameMs, String label, int volPct, String mbcMode, String btMode) {
            this.pkg = pkg;
            this.target = target;
            this.frameMs = frameMs;
            this.label = (label == null || label.isEmpty()) ? pkg : label;
            this.volPct = (volPct >= 0 && volPct <= 100) ? volPct : -1;
            this.mbcMode = isValidMbcMode(mbcMode) ? mbcMode : "";
            this.btMode = ("lowlat".equals(btMode) || "hires".equals(btMode)) ? btMode : "";
        }
    }

    static Map<String, AppRule> loadAppRules() {
        return loadAppRulesFromFile(APP_RULES_CONF);
    }

    static Map<String, AppRule> loadAppRulesFromFile(String path) {
        Map<String, AppRule> map = new LinkedHashMap<>();
        File f = new File(path);
        if (!f.exists() || f.length() == 0) return map;
        String txt = readText(path);
        if (txt == null) return map;
        for (String raw : txt.split("\n")) {
            String line = raw.replace("\r", "").trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            String[] parts = line.split("\t", 7);
            if (parts.length < 2) continue;
            String pkg = parts[0].trim();
            String target = parts[1].trim().toLowerCase(Locale.US);
            if (pkg.isEmpty() || !isValidAppTarget(target)) continue;
            int fm = 0;
            if (parts.length >= 3 && !parts[2].trim().isEmpty()) {
                try {
                    int parsed = Integer.parseInt(parts[2].trim());
                    if (parsed == 10 || parsed == 20 || parsed == 40) fm = parsed;
                } catch (Throwable ignored) {}
            }
            String label = (parts.length >= 4) ? parts[3].trim() : "";
            int volPct = -1;
            if (parts.length >= 5 && !parts[4].trim().isEmpty()) {
                try {
                    int pv = Integer.parseInt(parts[4].trim());
                    if (pv >= 0 && pv <= 100) volPct = pv;
                } catch (Throwable ignored) {}
            }
            String mbcMode = "";
            if (parts.length >= 6) {
                String mm = parts[5].trim().toLowerCase(Locale.US);
                if (isValidMbcMode(mm)) mbcMode = mm;
            }
            String btMode = "";
            if (parts.length >= 7) {
                String bm = parts[6].trim().toLowerCase(Locale.US);
                if ("lowlat".equals(bm) || "hires".equals(bm)) btMode = bm;
            }
            map.put(pkg, new AppRule(pkg, target, fm, label, volPct, mbcMode, btMode));
        }
        return map;
    }

    static final class EngineConfig {
        String engineMode = "auto";     // auto(原生1.5ms优先,异常自动回退) | fft(兼容DynamicsProcessing)
        String preset = "dolby_plus";   // dolby_plus | bass | balanced | punch | vocal | custom | slot:<id>
        int drive = 1;                  // 0=保守, 1=标准软推力, 2=强效软推力
        int vbass = 20;                 // 0..100% 非对称虚拟低音（1216 1.0x / 1012H 0.25x，协同杜比 virtual-bass）
        int width = 50;                 // 0..100% 横屏 RACE 串扰消除拓宽（420Hz / 0.198ms，竖屏自动收回）
        boolean mbcEnabled = true;      // 5段软拐点 MBC
        String mbcMode = "standard";    // standard | night | cinema
        boolean volAdapt = true;        // ISO-226 音量自适应 + 高音量冲程/削波保护
        boolean asym = true;            // 实测声学上下扬独立校准 + 旋转镜像
        float balPort = 0f;             // -3.0..+3.0 dB（竖屏平衡，正=上扬1012更响）
        float balLand = 0f;             // -3.0..+3.0 dB（横屏平衡，正=观感左侧更响）
        float hpfHz = 110f;             // 下扬 1216 高通基准 (0=关, 60..180；上扬 1012H 自动 max(230, base+120))
        int frameMs = 20;               // 10 | 20 | 40 ms（兼容模式生效）
        int paDrive = 0;                // xaga 双 TFA9874 保持 100% 原厂（固定为 0，零寄存器写入）
        boolean smoothCustom = true;    // custom 模式下 2 字段 conf 是否 64 段单调样条平滑
        boolean appAuto = true;         // 应用专属音效自动切换总开关
        boolean notifyStatus = true;    // 通知栏实时状态常驻显示（音效/杜比/横竖屏角度）
        boolean daxEnhance = true;      // 是否无损挂载外放增强版 dax-default.xml（下次重启生效）
        boolean dolbySceneAuto = true;  // 外放 / 蓝牙与有线耳机杜比双场景独立记忆自动切换
        boolean btAutoRestore = true;   // 蓝牙耳机按设备记忆并在重连时自动恢复编码/采样率/码率偏好
        boolean btSmartAbr = false;     // 锁高码率遇强干扰连续丢包时智能降一档防卡顿，稳定后自动回升
        boolean hpEqOn = false;         // 耳机独立 PEQ 调音槽开关（默认关以保持纯净直出，开启仅对耳机生效）
        String hpPreset = "hp_custom";  // 耳机纯净 EQ 槽位（hp_custom | custom | slot:s<N>）
        String wiredName = "";          // 3.5mm 有线耳机自定义名称（如：水月雨 竹 3；留空显示默认）
        float bassTrim = 0f;            // -6..+6 dB
        float midTrim = 0f;             // -6..+6 dB
        float trebleTrim = 0f;          // -6..+6 dB

        // 自定义 EQ：兼容旧版 freq:gain，也支持全频参数均衡 PEQ (freq:gain:Q[:PK|LS|HS|HP|LP])
        boolean customIsPeq = false;
        float[] customFreq = new float[0];
        float[] customGain = new float[0];
        float[] customQ = new float[0];
        int[] customType = new int[0];  // 0=PK, 1=LS, 2=HS, 3=HP, 4=LP
        // 槽位级增幅器/动态处理覆盖（来自 #@preamp / #@bal / #@limiter / #@mbc 注释指令，1:1 还原 FlowMix 配置）
        float slotPreampDb = 0f;
        float slotBalDb = 0f;
        boolean slotLimSet = false;
        boolean slotLimOn = true;
        float slotLimThr = -1f;
        float slotLimRatio = 16f;
        float slotLimAtk = 1.5f;
        float slotLimRel = 50f;
        float slotLimPost = 0f;
        List<float[]> slotMbc = new ArrayList<>();
        List<float[]> customMbc = new ArrayList<>(); // [fq, thr, ratio, att, rel, knee, preG, postG]
        boolean limiterSetInEngine = false;
        boolean limiterOverride = false;
        boolean limiterEnabled = true;
        float limiterThreshold = -1f;

        boolean forceOff = false;
        boolean allDevices = false;

        EngineConfig deriveWith(String overridePreset, int overrideFrameMs, String overrideMbcMode) {
            EngineConfig d = new EngineConfig();
            d.engineMode = this.engineMode;
            d.preset = overridePreset;
            d.drive = this.drive;
            d.vbass = this.vbass;
            d.width = this.width;
            d.mbcEnabled = this.mbcEnabled;
            d.mbcMode = isValidMbcMode(overrideMbcMode) ? overrideMbcMode : this.mbcMode;
            d.volAdapt = this.volAdapt;
            d.asym = this.asym;
            d.balPort = this.balPort;
            d.balLand = this.balLand;
            d.hpfHz = this.hpfHz;
            d.frameMs = (overrideFrameMs == 10 || overrideFrameMs == 20 || overrideFrameMs == 40)
                    ? overrideFrameMs : this.frameMs;
            d.paDrive = this.paDrive;
            d.smoothCustom = this.smoothCustom;
            d.appAuto = this.appAuto;
            d.notifyStatus = this.notifyStatus;
            d.daxEnhance = this.daxEnhance;
            d.dolbySceneAuto = this.dolbySceneAuto;
            d.btAutoRestore = this.btAutoRestore;
            d.btSmartAbr = this.btSmartAbr;
            d.hpEqOn = this.hpEqOn;
            d.hpPreset = this.hpPreset;
            d.wiredName = this.wiredName;
            d.bassTrim = this.bassTrim;
            d.midTrim = this.midTrim;
            d.trebleTrim = this.trebleTrim;
            d.customMbc = this.customMbc;
            d.limiterSetInEngine = this.limiterSetInEngine;
            d.limiterOverride = this.limiterOverride;
            d.limiterEnabled = this.limiterEnabled;
            d.limiterThreshold = this.limiterThreshold;
            d.forceOff = this.forceOff;
            d.allDevices = this.allDevices;
            if (isCustomPreset(overridePreset)) {
                if (overridePreset.equals(this.preset)) {
                    d.customIsPeq = this.customIsPeq;
                    d.customFreq = this.customFreq;
                    d.customGain = this.customGain;
                    d.customQ = this.customQ;
                    d.customType = this.customType;
                    d.slotPreampDb = this.slotPreampDb;
                    d.slotBalDb = this.slotBalDb;
                    d.slotLimSet = this.slotLimSet;
                    d.slotLimOn = this.slotLimOn;
                    d.slotLimThr = this.slotLimThr;
                    d.slotLimRatio = this.slotLimRatio;
                    d.slotLimAtk = this.slotLimAtk;
                    d.slotLimRel = this.slotLimRel;
                    d.slotLimPost = this.slotLimPost;
                    d.slotMbc = this.slotMbc;
                } else {
                    loadCustomEqFromFile(d, resolveCustomEqPath(overridePreset));
                }
            }
            return d;
        }

        /** 耳机 / 外接设备纯净副本：剥离全部微扬声器物理补偿与声场渲染，保留用户 EQ 与三频微调 */
        EngineConfig deriveForExternal() {
            EngineConfig d = this.deriveWith(this.preset, this.frameMs, this.mbcMode);
            d.drive = 0;
            d.vbass = 0;
            d.width = 0;
            d.mbcEnabled = !this.customMbc.isEmpty();
            d.volAdapt = false;
            d.asym = false;
            d.balPort = 0f;
            d.balLand = 0f;
            d.hpfHz = 0f;
            d.paDrive = 0;
            return d;
        }

        /** 耳机独立 PEQ 副本：加载 hpPreset（支持 16 槽位或 hp_eq.conf），严格零微扬声器补偿/非对称/虚拟低音/拓宽 */
        EngineConfig deriveForHeadphonePeq() {
            String target = isCustomPreset(this.hpPreset) ? this.hpPreset : "hp_custom";
            EngineConfig d = this.deriveWith(target, this.frameMs, this.mbcMode);
            d.drive = 0;
            d.vbass = 0;
            d.width = 0;
            d.mbcEnabled = false;
            d.volAdapt = false;
            d.asym = false;
            d.balPort = 0f;
            d.balLand = 0f;
            d.hpfHz = 0f;
            d.paDrive = 0;
            d.bassTrim = 0f;
            d.midTrim = 0f;
            d.trebleTrim = 0f;
            return d;
        }

        String signature() {
            StringBuilder sb = new StringBuilder(240);
            sb.append("em=").append(engineMode)
              .append('|').append(preset).append("|d=").append(drive)
              .append("|vb=").append(vbass).append("|wd=").append(width)
              .append("|m=").append(mbcEnabled ? 1 : 0).append(':').append(mbcMode)
              .append("|v=").append(volAdapt ? 1 : 0)
              .append("|a=").append(asym ? 1 : 0)
              .append(String.format(Locale.US, "|bal=%.1f,%.1f", balPort, balLand))
              .append("|hp=").append(Math.round(hpfHz))
              .append("|fm=").append(frameMs)
              .append("|pa=").append(paDrive)
              .append("|sm=").append(smoothCustom ? 1 : 0)
              .append("|aa=").append(appAuto ? 1 : 0)
              .append(String.format(Locale.US, "|tr=%.1f,%.1f,%.1f", bassTrim, midTrim, trebleTrim))
              .append("|off=").append(forceOff ? 1 : 0)
              .append("|all=").append(allDevices ? 1 : 0);
            if (limiterOverride) {
                sb.append("|lim=").append(limiterEnabled ? String.format(Locale.US, "%.1f", limiterThreshold) : "OFF");
            } else {
                sb.append("|lim=AUTO");
            }
            if (isCustomPreset(preset)) {
                if (Math.abs(slotPreampDb) > 0.005f) sb.append(String.format(Locale.US, "|sp=%.2f", slotPreampDb));
                if (Math.abs(slotBalDb) > 0.005f) sb.append(String.format(Locale.US, "|sb=%.2f", slotBalDb));
                if (slotLimSet) {
                    sb.append("|slim=").append(slotLimOn
                            ? String.format(Locale.US, "%.2f:%.2f:%.2f:%.1f:%.2f", slotLimThr, slotLimRatio, slotLimAtk, slotLimRel, slotLimPost)
                            : "OFF");
                }
                if (!slotMbc.isEmpty()) {
                    sb.append("|smbc=").append(slotMbc.size());
                    for (float[] m : slotMbc) sb.append(':').append(Math.round(m[0])).append('/').append(String.format(Locale.US, "%.1f", m[1]));
                }
                sb.append(customIsPeq ? "|peq=" : "|c=");
                for (int i = 0; i < customFreq.length; i++) {
                    sb.append(Math.round(customFreq[i])).append(':')
                      .append(String.format(Locale.US, "%.2f", customGain[i]));
                    if (customIsPeq) {
                        sb.append(':').append(String.format(Locale.US, "%.2f", customQ[i]))
                          .append(':').append(customType[i]);
                    }
                    sb.append(',');
                }
            }
            if (!customMbc.isEmpty()) {
                sb.append("|cmbc=");
                for (float[] m : customMbc) {
                    sb.append(Math.round(m[0])).append(':')
                      .append(String.format(Locale.US, "%.1f:%.1f:%.1f:%.1f:%.1f:%.1f;",
                              m[1], m[2], m[3], m[4], m[5], m[7]));
                }
            }
            return sb.toString();
        }
    }

    static float clamp(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    static int clampInt(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    static String readText(String path) {
        try {
            File f = new File(path);
            if (!f.exists() || !f.isFile()) return null;
            return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return null;
        }
    }

    static EngineConfig loadConfig() {
        EngineConfig c = new EngineConfig();
        c.forceOff = new File(OFF_FLAG).exists();
        c.allDevices = new File(ALL_DEVICES_FLAG).exists();

        String ec = readText(ENGINE_CONF);
        if (ec != null) {
            for (String raw : ec.split("\n")) {
                String line = raw.trim();
                if (line.isEmpty() || line.startsWith("#")) continue;
                int eq = line.indexOf('=');
                if (eq <= 0) continue;
                String k = line.substring(0, eq).trim().toLowerCase(Locale.US);
                String v = line.substring(eq + 1).trim();
                try {
                    switch (k) {
                        case "engine_mode":
                            String em = v.toLowerCase(Locale.US);
                            if ("auto".equals(em) || "fft".equals(em)) c.engineMode = em;
                            break;
                        case "preset":
                            String lv = v.toLowerCase(Locale.US);
                            if (isValidPresetValue(lv)) {
                                c.preset = lv;
                            }
                            break;
                        case "drive":
                            c.drive = clampInt(Integer.parseInt(v), 0, 2);
                            break;
                        case "vbass":
                            c.vbass = clampInt(Math.round(Float.parseFloat(v)), 0, 100);
                            break;
                        case "width":
                            c.width = clampInt(Math.round(Float.parseFloat(v)), 0, 100);
                            break;
                        case "mbc":
                            c.mbcEnabled = !v.equals("0") && !v.equalsIgnoreCase("false") && !v.equalsIgnoreCase("off");
                            break;
                        case "mbc_mode":
                            String mm = v.toLowerCase(Locale.US);
                            if (isValidMbcMode(mm)) c.mbcMode = mm;
                            break;
                        case "vol_adapt":
                            c.volAdapt = !v.equals("0") && !v.equalsIgnoreCase("false") && !v.equalsIgnoreCase("off");
                            break;
                        case "asym":
                            c.asym = !v.equals("0") && !v.equalsIgnoreCase("false") && !v.equalsIgnoreCase("off");
                            break;
                        case "bal_port":
                            c.balPort = clamp(Float.parseFloat(v), -3f, 3f);
                            break;
                        case "bal_land":
                            c.balLand = clamp(Float.parseFloat(v), -3f, 3f);
                            break;
                        case "hpf_hz":
                            float hp = Float.parseFloat(v);
                            c.hpfHz = (hp <= 0f) ? 0f : clamp(hp, 60f, 180f);
                            break;
                        case "frame_ms":
                            int fm = Integer.parseInt(v);
                            c.frameMs = (fm <= 12) ? 10 : (fm >= 30 ? 40 : 20);
                            break;
                        case "pa_drive":
                            c.paDrive = clampInt(Integer.parseInt(v), 0, 3);
                            break;
                        case "smooth_custom":
                            c.smoothCustom = !v.equals("0") && !v.equalsIgnoreCase("false");
                            break;
                        case "app_auto":
                            c.appAuto = !v.equals("0") && !v.equalsIgnoreCase("false") && !v.equalsIgnoreCase("off");
                            break;
                        case "notify_status":
                            c.notifyStatus = !v.equals("0") && !v.equalsIgnoreCase("false") && !v.equalsIgnoreCase("off");
                            break;
                        case "dax_enhance":
                            c.daxEnhance = !v.equals("0") && !v.equalsIgnoreCase("false") && !v.equalsIgnoreCase("off");
                            break;
                        case "dolby_scene_auto":
                            c.dolbySceneAuto = !v.equals("0") && !v.equalsIgnoreCase("false") && !v.equalsIgnoreCase("off");
                            break;
                        case "bt_auto_restore":
                            c.btAutoRestore = !v.equals("0") && !v.equalsIgnoreCase("false") && !v.equalsIgnoreCase("off");
                            break;
                        case "bt_smart_abr":
                            c.btSmartAbr = !v.equals("0") && !v.equalsIgnoreCase("false") && !v.equalsIgnoreCase("off");
                            break;
                        case "hp_eq_on":
                            c.hpEqOn = !v.equals("0") && !v.equalsIgnoreCase("false") && !v.equalsIgnoreCase("off");
                            break;
                        case "hp_preset": {
                            String hpVal = v.toLowerCase(Locale.US);
                            if (isCustomPreset(hpVal)) c.hpPreset = hpVal;
                            break;
                        }
                        case "wired_name":
                            c.wiredName = v.length() > 36 ? v.substring(0, 36) : v;
                            break;
                        case "bass_trim":
                            c.bassTrim = clamp(Float.parseFloat(v), -6f, 6f);
                            break;
                        case "mid_trim":
                            c.midTrim = clamp(Float.parseFloat(v), -6f, 6f);
                            break;
                        case "treble_trim":
                            c.trebleTrim = clamp(Float.parseFloat(v), -6f, 6f);
                            break;
                        case "limiter":
                            c.limiterSetInEngine = true;
                            String lt = v.toLowerCase(Locale.US);
                            if (lt.equals("auto") || lt.isEmpty()) {
                                c.limiterOverride = false;
                                c.limiterEnabled = true;
                            } else if (lt.equals("-99") || lt.equals("off")) {
                                c.limiterOverride = true;
                                c.limiterEnabled = false;
                            } else {
                                c.limiterThreshold = clamp(Float.parseFloat(lt), -24f, 0f);
                                c.limiterOverride = true;
                                c.limiterEnabled = true;
                            }
                            break;
                    }
                } catch (Throwable ignored) {}
            }
        }

        // 解析自定义曲线（custom 读 conf，slot:<id> 读 slots/<id>.conf）
        loadCustomEqFromFile(c, resolveCustomEqPath(c.preset));
        // 解析自定义 mbc（可选覆盖内置 5 段 MBC）
        parseCustomMbc(c);
        // 解析旧版 limiter 独立文件（仅当 engine.conf 未显式声明 limiter 时回退）
        if (!c.limiterSetInEngine) {
            String limTxt = readText(LIM_CONF);
            if (limTxt != null) {
                String t = limTxt.trim().toLowerCase(Locale.US);
                if (!t.isEmpty() && !t.equals("auto")) {
                    if (t.equals("-99") || t.equals("off")) {
                        c.limiterOverride = true;
                        c.limiterEnabled = false;
                    } else {
                        try {
                            c.limiterThreshold = clamp(Float.parseFloat(t), -24f, 0f);
                            c.limiterOverride = true;
                            c.limiterEnabled = true;
                        } catch (Throwable ignored) {}
                    }
                }
            }
        }
        return c;
    }

    static int parseFilterType(String s) {
        if (s == null) return 0;
        String u = s.trim().toUpperCase(Locale.US);
        if (u.equals("LS") || u.equals("LSC") || u.equals("LOWSHELF")) return 1;
        if (u.equals("HS") || u.equals("HSC") || u.equals("HIGHSHELF")) return 2;
        if (u.equals("HP") || u.equals("HPF") || u.equals("HIGHPASS")) return 3;
        if (u.equals("LP") || u.equals("LPF") || u.equals("LOWPASS")) return 4;
        return 0; // PK / Bell
    }

    static void parseCustomEq(EngineConfig c) {
        loadCustomEqFromFile(c, resolveCustomEqPath(c.preset));
    }

    static void loadCustomEqFromFile(EngineConfig c, String path) {
        c.customIsPeq = false;
        c.customFreq = new float[0];
        c.customGain = new float[0];
        c.customQ = new float[0];
        c.customType = new int[0];
        c.slotPreampDb = 0f;
        c.slotBalDb = 0f;
        c.slotLimSet = false;
        c.slotLimOn = true;
        c.slotLimThr = -1f;
        c.slotLimRatio = 16f;
        c.slotLimAtk = 1.5f;
        c.slotLimRel = 50f;
        c.slotLimPost = 0f;
        c.slotMbc = new ArrayList<>();
        String txt = readText(path);
        if (txt == null) return;
        float[] fr = new float[MAX_CUSTOM_POINTS];
        float[] gn = new float[MAX_CUSTOM_POINTS];
        float[] qv = new float[MAX_CUSTOM_POINTS];
        int[] tp = new int[MAX_CUSTOM_POINTS];
        boolean hasPeq = false;
        int n = 0;
        for (String raw : txt.split("\n")) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            if (line.startsWith("#@")) {
                String[] kv = line.substring(2).trim().split("\\s+");
                if (kv.length >= 2) {
                    String cmd = kv[0].toLowerCase(Locale.US);
                    try {
                        if ("preamp".equals(cmd) || "loudness".equals(cmd)) {
                            c.slotPreampDb = clamp(Float.parseFloat(kv[1]), -24f, 18f);
                        } else if ("bal".equals(cmd) || "balance".equals(cmd)) {
                            c.slotBalDb = clamp(Float.parseFloat(kv[1]), -12f, 12f);
                        } else if ("limiter".equals(cmd)) {
                            c.slotLimSet = true;
                            if ("off".equalsIgnoreCase(kv[1]) || "0".equals(kv[1]) || "false".equalsIgnoreCase(kv[1])) {
                                c.slotLimOn = false;
                            } else {
                                c.slotLimOn = true;
                                int idx = ("on".equalsIgnoreCase(kv[1]) || "1".equals(kv[1]) || "true".equalsIgnoreCase(kv[1])) ? 2 : 1;
                                if (kv.length > idx) c.slotLimThr = clamp(Float.parseFloat(kv[idx]), -24f, 0f);
                                if (kv.length > idx + 1) c.slotLimRatio = clamp(Float.parseFloat(kv[idx + 1]), 1f, 30f);
                                if (kv.length > idx + 2) c.slotLimAtk = clamp(Float.parseFloat(kv[idx + 2]), 0.1f, 200f);
                                if (kv.length > idx + 3) c.slotLimRel = clamp(Float.parseFloat(kv[idx + 3]), 5f, 1000f);
                                if (kv.length > idx + 4) c.slotLimPost = clamp(Float.parseFloat(kv[idx + 4]), -12f, 12f);
                            }
                        } else if ("mbc".equals(cmd) && c.slotMbc.size() < 14) {
                            String[] mp = kv[1].split(":");
                            if (mp.length >= 3) {
                                float fq = clamp(Float.parseFloat(mp[0]), 40f, 24000f);
                                float th = clamp(Float.parseFloat(mp[1]), -60f, 0f);
                                float ra = clamp(Float.parseFloat(mp[2]), 1f, 30f);
                                float at = mp.length > 3 ? clamp(Float.parseFloat(mp[3]), 0.5f, 200f) : 5f;
                                float rl = mp.length > 4 ? clamp(Float.parseFloat(mp[4]), 10f, 1000f) : 70f;
                                float kn = mp.length > 5 ? clamp(Float.parseFloat(mp[5]), 0f, 24f) : 8f;
                                float pg = mp.length > 6 ? clamp(Float.parseFloat(mp[6]), -12f, 12f) : 0f;
                                float og = mp.length > 7 ? clamp(Float.parseFloat(mp[7]), -12f, 12f) : 0f;
                                c.slotMbc.add(new float[]{fq, th, ra, at, rl, kn, pg, og});
                            }
                        }
                    } catch (Throwable ignored) {}
                }
                continue;
            }
            if (line.startsWith("#")) continue;
            if (n >= MAX_CUSTOM_POINTS) continue;
            String[] parts = line.split(":");
            if (parts.length < 2) continue;
            try {
                float f = Float.parseFloat(parts[0].trim());
                float g = Float.parseFloat(parts[1].trim());
                float q = 1.4f;
                int t = 0;
                if (parts.length >= 3 && !parts[2].trim().isEmpty()) {
                    q = clamp(Float.parseFloat(parts[2].trim()), 0.3f, 12.0f);
                    hasPeq = true;
                }
                if (parts.length >= 4 && !parts[3].trim().isEmpty()) {
                    t = parseFilterType(parts[3]);
                    hasPeq = true;
                }
                if (f >= 15f && f <= 24000f) {
                    fr[n] = f;
                    gn[n] = clamp(g, -24f, 15f);
                    qv[n] = q;
                    tp[n] = t;
                    n++;
                }
            } catch (Throwable ignored) {}
        }
        c.customIsPeq = hasPeq;
        if (!hasPeq) {
            // 传统 freq:gain 样条点：升序排序并去重
            for (int i = 1; i < n; i++) {
                float kf = fr[i], kg = gn[i];
                int j = i - 1;
                while (j >= 0 && fr[j] > kf) { fr[j + 1] = fr[j]; gn[j + 1] = gn[j]; j--; }
                fr[j + 1] = kf; gn[j + 1] = kg;
            }
            int m = 0;
            for (int i = 0; i < n; i++) {
                if (m > 0 && Math.abs(fr[i] - fr[m - 1]) < 1f) { gn[m - 1] = gn[i]; continue; }
                fr[m] = fr[i]; gn[m] = gn[i]; qv[m] = 1.4f; tp[m] = 0; m++;
            }
            n = m;
        }
        c.customFreq = Arrays.copyOf(fr, n);
        c.customGain = Arrays.copyOf(gn, n);
        c.customQ = Arrays.copyOf(qv, n);
        c.customType = Arrays.copyOf(tp, n);
    }

    static void parseCustomMbc(EngineConfig c) {
        String txt = readText(MBC_CONF);
        if (txt == null) return;
        List<float[]> list = new ArrayList<>();
        for (String raw : txt.split("\n")) {
            if (list.size() >= 14) break;
            String ln = raw.trim();
            if (ln.isEmpty() || ln.startsWith("#")) continue;
            String[] p = ln.split(":");
            if (p.length < 3) continue;
            try {
                float fq = clamp(Float.parseFloat(p[0].trim()), 40f, 24000f);
                float th = clamp(Float.parseFloat(p[1].trim()), -60f, 0f);
                float ra = clamp(Float.parseFloat(p[2].trim()), 1f, 30f);
                float at = p.length > 3 ? clamp(Float.parseFloat(p[3].trim()), 0.5f, 200f) : 5f;
                float rl = p.length > 4 ? clamp(Float.parseFloat(p[4].trim()), 10f, 1000f) : 70f;
                float kn = p.length > 5 ? clamp(Float.parseFloat(p[5].trim()), 0f, 24f) : 8f;
                float pg = p.length > 6 ? clamp(Float.parseFloat(p[6].trim()), -12f, 12f) : 0f;
                float og = p.length > 7 ? clamp(Float.parseFloat(p[7].trim()), -12f, 12f) : 0f;
                list.add(new float[]{fq, th, ra, at, rl, kn, pg, og});
            } catch (Throwable ignored) {}
        }
        list.sort((a, b) -> Float.compare(a[0], b[0]));
        // 严格递增去重
        for (float[] row : list) {
            if (!c.customMbc.isEmpty() && Math.abs(row[0] - c.customMbc.get(c.customMbc.size() - 1)[0]) < 10f) {
                c.customMbc.set(c.customMbc.size() - 1, row);
            } else {
                c.customMbc.add(row);
            }
        }
    }

    // -------------------------------------------------------------------------
    // 数学 DSP 核心（与 Python 仿真逐项对齐）
    // -------------------------------------------------------------------------
    static final class FreqGrid {
        final float[] cutoffHz;
        final float[] centerHz;
        final float binWidthHz;
        final int bandCount;

        FreqGrid(int frameMs) {
            // 在 48kHz 与 384kHz（hifi_src_bypass）下，FFT 块长按 2 的幂等比缩放，
            // 故单 bin 宽度完全一致：10ms=93.75Hz, 20ms=46.875Hz, 40ms=23.4375Hz
            int refBlock = (frameMs <= 12) ? 512 : (frameMs >= 30 ? 2048 : 1024);
            float fs = 48000f;
            float bw = fs / refBlock;
            int half = refBlock / 2;
            int linearEnd = (refBlock == 512) ? 16 : (refBlock == 2048 ? 39 : 24);
            int logTarget = (refBlock == 512) ? 32 : (refBlock == 2048 ? 56 : 42);

            List<Integer> stops = new ArrayList<>();
            for (int b = 0; b <= linearEnd; b++) stops.add(b);
            double fStart = (linearEnd + 1) * (double) bw;
            double fEnd = fs / 2.0;
            for (int i = 0; i < logTarget; i++) {
                double frac = (double) i / Math.max(1, logTarget - 1);
                double fl = fStart * Math.pow(fEnd / fStart, frac);
                int b = (int) (0.5 + fl * refBlock / fs);
                if (b > stops.get(stops.size() - 1) && b < half) {
                    stops.add(b);
                }
            }
            if (stops.get(stops.size() - 1) < half - 1) {
                stops.add(half - 1);
            }
            int n = Math.min(stops.size(), MAX_ENGINE_BANDS);
            this.bandCount = n;
            this.binWidthHz = bw;
            this.cutoffHz = new float[n];
            this.centerHz = new float[n];
            int prev = -1;
            for (int i = 0; i < n; i++) {
                int bs = stops.get(i);
                int b0 = prev + 1;
                // 使用精确 bin 中心作为 cutoff，确保 DPFrequency int(0.5 + f*N/fs) == bs
                // 最后一段设为 24000Hz 兜底覆盖高频
                this.cutoffHz[i] = (i == n - 1) ? 24000f : (bs * bw);
                this.centerHz[i] = 0.5f * (b0 + bs) * bw;
                prev = bs;
            }
        }
    }

    static double bell(double f, double fc, double gainDb, double q) {
        double fs = Math.max(f, 1.0);
        double x = q * (fs / fc - fc / fs);
        return gainDb / (1.0 + x * x);
    }

    static double highShelf(double f, double fc, double gainDb, double slope) {
        double fs = Math.max(f, 1.0);
        double u = (Math.log(fs / fc) / Math.log(2.0)) * slope * 2.0;
        return gainDb * (0.5 * (1.0 + Math.tanh(u)));
    }

    static double lowShelf(double f, double fc, double gainDb, double slope) {
        double fs = Math.max(f, 1.0);
        double u = (Math.log(fc / fs) / Math.log(2.0)) * slope * 2.0;
        return gainDb * (0.5 * (1.0 + Math.tanh(u)));
    }

    static double hpfDb(double f, double fc) {
        if (fc <= 1.0) return 0.0;
        if (f < 1.0) return -24.0;
        double r = fc / f;
        double r8 = r * r; r8 *= r8; r8 *= r8; // 4阶 Butterworth: (fc/f)^8
        double mag = 1.0 / Math.sqrt(1.0 + r8);
        return Math.max(-24.0, 20.0 * Math.log10(mag + 1e-12));
    }

    /**
     * 单调三次 Hermite 样条（PCHIP，Fritsch-Carlson）在 log2(f) 空间平滑插值
     * 保证精确穿过用户设定点且绝不产生过冲振铃。
     */
    static float[] buildPchipLogCurve(float[] ptFreq, float[] ptGain, float[] evalFreq) {
        int n = ptFreq.length;
        float[] out = new float[evalFreq.length];
        if (n == 0) return out;
        if (n == 1) {
            Arrays.fill(out, ptGain[0]);
            return out;
        }
        double[] x = new double[n];
        double[] y = new double[n];
        for (int i = 0; i < n; i++) {
            x[i] = Math.log(Math.max(ptFreq[i], 20.0)) / Math.log(2.0);
            y[i] = ptGain[i];
        }
        double[] h = new double[n - 1];
        double[] d = new double[n - 1];
        for (int i = 0; i < n - 1; i++) {
            h[i] = Math.max(1e-6, x[i + 1] - x[i]);
            d[i] = (y[i + 1] - y[i]) / h[i];
        }
        double[] m = new double[n];
        m[0] = d[0];
        m[n - 1] = d[n - 2];
        for (int i = 1; i < n - 1; i++) {
            if (d[i - 1] * d[i] <= 0.0) {
                m[i] = 0.0;
            } else {
                double w1 = 2.0 * h[i] + h[i - 1];
                double w2 = h[i] + 2.0 * h[i - 1];
                m[i] = (w1 + w2) / (w1 / d[i - 1] + w2 / d[i]);
            }
        }
        for (int k = 0; k < evalFreq.length; k++) {
            double xq = Math.log(Math.max(evalFreq[k], 20.0)) / Math.log(2.0);
            if (xq <= x[0]) {
                out[k] = (float) y[0];
            } else if (xq >= x[n - 1]) {
                out[k] = (float) y[n - 1];
            } else {
                int i = 0;
                while (i < n - 2 && xq > x[i + 1]) i++;
                double t = (xq - x[i]) / h[i];
                double t2 = t * t, t3 = t2 * t;
                double h00 = 2 * t3 - 3 * t2 + 1;
                double h10 = t3 - 2 * t2 + t;
                double h01 = -2 * t3 + 3 * t2;
                double h11 = t3 - t2;
                double val = h00 * y[i] + h10 * h[i] * m[i] + h01 * y[i + 1] + h11 * h[i] * m[i + 1];
                out[k] = (float) clamp((float) val, -24f, 15f);
            }
        }
        return out;
    }

    /** 一次完整的声学计算快照（供写入 DynamicsProcessing 与生成 status.json） */
    static final class ComputedDsp {
        int frameMs;
        int bandCount;
        float binWidthHz;
        boolean rawStaircase;
        float[] cutoffs;
        float[] centers;
        float[] preCh0;
        float[] preCh1;
        float[] postCh0;
        float[] postCh1;
        float inputGainDb;
        float inputGainDbCh0;
        float inputGainDbCh1;
        float effectiveHpfHz;
        float lowFactor;
        float hiFactor;
        int modeCh0;
        int modeCh1;
        boolean mbcEnabled;
        List<float[]> mbcBands; // [cut, thr, ratio, att, rel, knee, preG, postG]
        boolean limEnabled;
        float limThresholdDb;
        float limRatio;
        float limAttackMs;
        float limReleaseMs;
        float limPostGainDb;
        boolean swapped;       // true = 180/270度 HAL 镜像声道
        boolean isLandscape;   // true = 90/270度 横屏
        boolean externalRoute; // true = 耳机/外接音频纯净直通（跳过扬声器物理校准）
        boolean canUseNative;
        List<float[]> biquadsCh0; // [freq, gainDb, q, type]
        List<float[]> biquadsCh1;

        String archKey() {
            return frameMs + ":" + bandCount + ":" + (mbcEnabled ? mbcBands.size() : 0)
                    + ":" + (rawStaircase ? 1 : 0) + ":" + (limEnabled ? 1 : 0);
        }
    }

    static double effectiveUnitHpf(double baseHpf, int speakerMode) {
        if (baseHpf <= 1.0) return 0.0;
        if (speakerMode == 1) return Math.max(230.0, baseHpf + 120.0); // 上扬 1012H 非对称保护高通
        return baseHpf; // 下扬 1216 承担低频下潜
    }

    static double preEqPhysicalDb(double f, int speakerMode, double hpfFc) {
        return preEqPhysicalDb(f, speakerMode, hpfFc, "dolby_plus", true);
    }

    static void appendPreEqBiquads(List<float[]> dst, int speakerMode, String preset, boolean isLandscape) {
        // Redmi Note 11T Pro (xaga) 官方 A14 杜比 DAP 基线双麦实测校准（1012H 上扬 + 1216 下扬）
        // 600Hz–12kHz 左右偏差均值由 -6.33 dB 收敛至 +0.14 dB，RMS 由 7.67 dB 降至 2.33 dB
        if (speakerMode == 1) { // 物理上扬 1012H
            dst.add(new float[]{600f,    2.8f, 1.05f, 0f});
            dst.add(new float[]{1120f,   4.2f, 1.15f, 0f});
            dst.add(new float[]{2550f,   1.5f, 1.80f, 0f});
            dst.add(new float[]{3180f,  -5.2f, 2.60f, 0f}); // 精准压平 1012H 3.15kHz 尖峰
            dst.add(new float[]{5200f,   3.2f, 1.35f, 0f});
            dst.add(new float[]{9200f,   4.4f, 1.25f, 0f});
            dst.add(new float[]{15200f, -3.4f, 2.00f, 0f});
            if (!isLandscape) {
                // xaga 竖屏杜比 speaker_portrait 为全 0 dB 直线，温和补齐横屏杜比缺失的 650Hz 与 4.1kHz 压制
                dst.add(new float[]{650f,  -2.5f, 1.10f, 0f});
                dst.add(new float[]{2000f, -1.5f, 1.60f, 0f});
                dst.add(new float[]{4100f, -2.2f, 1.15f, 0f});
            }
        } else if (speakerMode == 2) { // 物理下扬 1216
            dst.add(new float[]{580f,    2.4f, 1.10f, 0f});
            dst.add(new float[]{1150f,  -1.8f, 1.20f, 0f});
            dst.add(new float[]{2950f,   2.0f, 1.60f, 0f});
            dst.add(new float[]{6300f,  -1.8f, 1.80f, 0f});
            dst.add(new float[]{9800f,  -2.0f, 1.50f, 0f});
            if (!isLandscape) {
                dst.add(new float[]{680f,  -1.8f, 1.15f, 0f});
                dst.add(new float[]{3800f, -3.0f, 1.05f, 0f});
            }
        } else { // 对称模式 (asym=off)
            dst.add(new float[]{590f,    2.6f, 1.08f, 0f});
            dst.add(new float[]{1135f,   1.2f, 1.18f, 0f});
            dst.add(new float[]{3100f,  -1.6f, 2.10f, 0f});
            dst.add(new float[]{5750f,   0.7f, 1.55f, 0f});
            dst.add(new float[]{9500f,   1.2f, 1.35f, 0f});
            if (!isLandscape) {
                dst.add(new float[]{665f,  -2.2f, 1.12f, 0f});
                dst.add(new float[]{3950f, -2.6f, 1.10f, 0f});
            }
        }
    }

    static double evalBiquadSpecDb(double f, float[] b) {
        int t = (int) b[3];
        if (t == 0) return bell(f, b[0], b[1], b[2]);
        if (t == 1 || t == 5) return lowShelf(f, b[0], b[1], b[2]);
        if (t == 2 || t == 6) return highShelf(f, b[0], b[1], b[2]);
        if (t == 3) return hpf2Db(f, b[0]);
        if (t == 4) return lpfDb(f, b[0]);
        return 0.0;
    }

    static double preEqPhysicalDb(double f, int speakerMode, double hpfFc, String preset, boolean isLandscape) {
        double fc = effectiveUnitHpf(hpfFc, speakerMode);
        double g = hpfDb(f, fc);
        if (speakerMode == 1) {
            double v = g + bell(f, 600.0, 2.8, 1.05) + bell(f, 1120.0, 4.2, 1.15)
                    + bell(f, 2550.0, 1.5, 1.80) + bell(f, 3180.0, -5.2, 2.60)
                    + bell(f, 5200.0, 3.2, 1.35) + bell(f, 9200.0, 4.4, 1.25)
                    + bell(f, 15200.0, -3.4, 2.00);
            if (!isLandscape) v += bell(f, 650.0, -2.5, 1.10) + bell(f, 2000.0, -1.5, 1.60) + bell(f, 4100.0, -2.2, 1.15);
            return v;
        } else if (speakerMode == 2) {
            double v = g + bell(f, 580.0, 2.4, 1.10) + bell(f, 1150.0, -1.8, 1.20)
                    + bell(f, 2950.0, 2.0, 1.60) + bell(f, 6300.0, -1.8, 1.80)
                    + bell(f, 9800.0, -2.0, 1.50);
            if (!isLandscape) v += bell(f, 680.0, -1.8, 1.15) + bell(f, 3800.0, -3.0, 1.05);
            return v;
        }
        double v = g + bell(f, 590.0, 2.6, 1.08) + bell(f, 1135.0, 1.2, 1.18)
                + bell(f, 3100.0, -1.6, 2.10) + bell(f, 5750.0, 0.7, 1.55)
                + bell(f, 9500.0, 1.2, 1.35);
        if (!isLandscape) v += bell(f, 665.0, -2.2, 1.12) + bell(f, 3950.0, -2.6, 1.10);
        return v;
    }

    static double lpfDb(double f, double fc) {
        if (fc <= 1.0) return 0.0;
        double r = Math.max(f, 1.0) / fc;
        double r4 = r * r; r4 *= r4;
        double mag = 1.0 / Math.sqrt(1.0 + r4);
        return Math.max(-24.0, 20.0 * Math.log10(mag + 1e-12));
    }

    static double hpf2Db(double f, double fc) {
        if (fc <= 1.0) return 0.0;
        if (f < 1.0) return -24.0;
        double r = fc / f;
        double r4 = r * r; r4 *= r4;
        double mag = 1.0 / Math.sqrt(1.0 + r4);
        return Math.max(-24.0, 20.0 * Math.log10(mag + 1e-12));
    }

    static float[] evalPeqCurve(float[] freq, float[] gain, float[] q, int[] type, float[] evalFreq) {
        float[] out = new float[evalFreq.length];
        for (int k = 0; k < evalFreq.length; k++) {
            double f = evalFreq[k];
            double sum = 0.0;
            for (int i = 0; i < freq.length; i++) {
                double fc = freq[i];
                double g = gain[i];
                double qi = q[i];
                int t = type[i];
                if (t == 0) {
                    if (Math.abs(g) > 1e-4) sum += bell(f, fc, g, qi);
                } else if (t == 1) {
                    if (Math.abs(g) > 1e-4) sum += lowShelf(f, fc, g, Math.max(0.4, qi));
                } else if (t == 2) {
                    if (Math.abs(g) > 1e-4) sum += highShelf(f, fc, g, Math.max(0.4, qi));
                } else if (t == 3) {
                    sum += hpf2Db(f, fc);
                } else if (t == 4) {
                    sum += lpfDb(f, fc);
                }
            }
            out[k] = clamp((float) sum, -24f, 15f);
        }
        return out;
    }

    static void appendPostPresetBiquads(List<float[]> dst, String preset) {
        switch (preset) {
            case "bass":
                // 澎湃低音（JBL 暖声重低频倾斜：强推 1216 低频承重区 + 挖除闷浊 + 主动柔化高频）
                dst.add(new float[]{135f,   5.5f, 0.95f, 0f});
                dst.add(new float[]{230f,   3.5f, 1.15f, 0f});
                dst.add(new float[]{520f,  -2.5f, 1.35f, 0f});
                dst.add(new float[]{4500f, -1.8f, 1.40f, 0f});
                dst.add(new float[]{9500f, -2.2f, 1.10f, 6f});
                break;
            case "balanced":
                // 均衡自然（监听参考直通：最小干预，完整保留 1012H+1216 实测平直基准）
                dst.add(new float[]{180f,   0.4f, 1.10f, 0f});
                dst.add(new float[]{420f,  -0.4f, 1.40f, 0f});
                break;
            case "punch":
                // 高能饱满（经典 Hi-Fi V-Shape 现场：鼓点冲击 + 中频主动后退拉宽声场 + 通透明亮高频）
                dst.add(new float[]{160f,   4.2f, 1.00f, 0f});
                dst.add(new float[]{750f,  -2.8f, 1.25f, 0f});
                dst.add(new float[]{1400f, -1.8f, 1.35f, 0f});
                dst.add(new float[]{5200f,  2.8f, 1.45f, 0f});
                dst.add(new float[]{10000f, 3.8f, 1.20f, 6f});
                break;
            case "vocal":
                // 清澈人声（广播/播客倒 V 聚焦：收紧低频防轰鸣 + 大幅推前口型结像 + 强压齿音毛刺）
                dst.add(new float[]{150f,  -3.0f, 1.05f, 0f});
                dst.add(new float[]{380f,  -2.2f, 1.30f, 0f});
                dst.add(new float[]{1600f,  3.2f, 1.20f, 0f});
                dst.add(new float[]{2800f,  3.8f, 1.35f, 0f});
                dst.add(new float[]{6500f, -2.5f, 1.80f, 0f});
                dst.add(new float[]{11000f,-3.0f, 1.15f, 6f});
                break;
            case "dolby_plus":
            default:
                // 杜比声场精校（Harman 温和流行默认主力：适度低频弹性 + 温和人声 + 空气感延伸）
                dst.add(new float[]{165f,   2.5f, 1.05f, 0f});
                dst.add(new float[]{450f,  -1.2f, 1.40f, 0f});
                dst.add(new float[]{2200f,  1.4f, 1.30f, 0f});
                dst.add(new float[]{10000f, 1.8f, 1.20f, 6f});
                break;
        }
    }

    static double postEqPresetDb(double f, String preset) {
        switch (preset) {
            case "bass":
                return bell(f, 135.0, 5.5, 0.95) + bell(f, 230.0, 3.5, 1.15) + bell(f, 520.0, -2.5, 1.35)
                        + bell(f, 4500.0, -1.8, 1.40) + highShelf(f, 9500.0, -2.2, 1.10);
            case "balanced":
                return bell(f, 180.0, 0.4, 1.10) + bell(f, 420.0, -0.4, 1.40);
            case "punch":
                return bell(f, 160.0, 4.2, 1.00) + bell(f, 750.0, -2.8, 1.25) + bell(f, 1400.0, -1.8, 1.35)
                        + bell(f, 5200.0, 2.8, 1.45) + highShelf(f, 10000.0, 3.8, 1.20);
            case "vocal":
                return bell(f, 150.0, -3.0, 1.05) + bell(f, 380.0, -2.2, 1.30) + bell(f, 1600.0, 3.2, 1.20)
                        + bell(f, 2800.0, 3.8, 1.35) + bell(f, 6500.0, -2.5, 1.80) + highShelf(f, 11000.0, -3.0, 1.15);
            case "dolby_plus":
            default:
                return bell(f, 165.0, 2.5, 1.05) + bell(f, 450.0, -1.2, 1.40) + bell(f, 2200.0, 1.4, 1.30)
                        + highShelf(f, 10000.0, 1.8, 1.20);
        }
    }

    static ComputedDsp computeDsp(EngineConfig cfg, int volIdx, int maxVol, int rotation) {
        return computeDsp(cfg, volIdx, maxVol, rotation, false);
    }

    static ComputedDsp computeDsp(EngineConfig cfg, int volIdx, int maxVol, int rotation, boolean externalRoute) {
        ComputedDsp out = new ComputedDsp();
        out.frameMs = cfg.frameMs;
        out.externalRoute = externalRoute;
        // 旋转 180(2) 或 270(3) 度时，OnePlus 13 HAL 会执行声道对调（仅内置扬声器需要镜像补偿）
        out.swapped = !externalRoute && (rotation == 2 || rotation == 3);
        out.isLandscape = !externalRoute && (rotation == 1 || rotation == 3);

        // 归一化音量到 0..160 标尺
        float v160 = (maxVol > 0) ? (volIdx * 160f / maxVol) : 110f;
        v160 = clamp(v160, 0f, 160f);

        // ---- 1. 软推力与音量自适应参数 ----
        float driveIn = externalRoute ? 0.0f : ((cfg.drive == 0) ? 0.0f : (cfg.drive == 1 ? 1.5f : 2.8f));
        float driveMk = externalRoute ? 0.0f : ((cfg.drive == 0) ? -1.0f : (cfg.drive == 1 ? 0.0f : 1.2f));
        if (!externalRoute && "punch".equals(cfg.preset)) {
            driveIn += 0.6f;
            driveMk += 0.6f;
        }
        float baseHpf = externalRoute ? 0f : cfg.hpfHz;
        if (!externalRoute && "vocal".equals(cfg.preset) && baseHpf > 0f && baseHpf < 135f) {
            baseHpf = 135f;
        } else if (!externalRoute && "bass".equals(cfg.preset) && baseHpf > 95f) {
            baseHpf = Math.max(95f, baseHpf - 20f); // 澎湃低音模式放宽下潜至 95Hz，仍过滤无效直流
        }

        float effHpf = baseHpf;
        float effInGain = driveIn + (isCustomPreset(cfg.preset) ? cfg.slotPreampDb : 0f);
        float effLimThr = externalRoute ? -1.0f : -3.0f;
        float lowFactor = 0f;
        float hiFactor = 0f;

        // 适配 xaga 15 级媒体音量：0 格静音不叠加增益，低音量(1..8格)与高音量(10..15格)平滑渐进过渡
        if (cfg.volAdapt && volIdx > 0) {
            if (v160 < 95f) {
                lowFactor = clamp((95f - v160) / 85f, 0f, 1f);
                effInGain += 2.2f * lowFactor;
                effLimThr = -2.5f;
            } else if (v160 > 105f) {
                hiFactor = clamp((v160 - 105f) / 55f, 0f, 1f);
                if (effHpf > 0f) effHpf += ("bass".equals(cfg.preset) ? 38f : 28f) * hiFactor;
                effInGain -= ("bass".equals(cfg.preset) ? 1.4f : 1.2f) * hiFactor;
                effLimThr = -3.0f - ("bass".equals(cfg.preset) ? 6.2f : 6.0f) * hiFactor;
            }
        }
        if ("night".equals(cfg.mbcMode) && cfg.mbcEnabled) {
            effLimThr = Math.max(-10.5f, effLimThr - 1.8f);
        }
        // 横/竖屏独立声道平衡（对称 ±0.5*bal，保持总响度与动态余量稳定）
        // 横屏下 ch0 始终为观感左侧（HAL 已处理 270° 镜像）；竖屏下正值偏向物理上扬 1012
        float balDeltaCh0 = externalRoute
                ? (isCustomPreset(cfg.preset) ? 0.5f * cfg.slotBalDb : 0f)
                : (out.isLandscape
                    ? (0.5f * cfg.balLand)
                    : ((out.swapped ? -0.5f : 0.5f) * cfg.balPort));
        out.inputGainDb = effInGain;
        out.inputGainDbCh0 = clamp(effInGain + balDeltaCh0, -20f, 18f);
        out.inputGainDbCh1 = clamp(effInGain - balDeltaCh0, -20f, 18f);
        out.effectiveHpfHz = effHpf;
        out.lowFactor = lowFactor;
        out.hiFactor = hiFactor;

        // ---- 2. Limiter 参数 ----
        // 耳机/外接纯净模式默认彻底关闭限幅器与 1.5ms 前瞻延迟（除非槽位通过 #@limiter 显式启用）
        out.limRatio = 16.0f;
        out.limAttackMs = 1.5f;
        out.limReleaseMs = 50.0f;
        out.limPostGainDb = 0f;
        if (isCustomPreset(cfg.preset) && cfg.slotLimSet) {
            out.limEnabled = cfg.slotLimOn;
            out.limThresholdDb = cfg.slotLimThr;
            out.limRatio = cfg.slotLimRatio;
            out.limAttackMs = cfg.slotLimAtk;
            out.limReleaseMs = cfg.slotLimRel;
            out.limPostGainDb = cfg.slotLimPost;
        } else if (externalRoute) {
            out.limEnabled = false;
            out.limThresholdDb = 0f;
        } else if (cfg.limiterOverride) {
            out.limEnabled = cfg.limiterEnabled;
            out.limThresholdDb = cfg.limiterThreshold;
        } else {
            out.limEnabled = true;
            out.limThresholdDb = effLimThr;
        }

        // ---- 3. MBC 多段软拐点压缩（分频点对齐 xaga 1012H+1216：260 / 880 / 2950 / 6400 Hz） ----
        out.mbcBands = new ArrayList<>();
        if (isCustomPreset(cfg.preset) && !cfg.slotMbc.isEmpty()) {
            out.mbcBands.addAll(cfg.slotMbc);
            out.mbcEnabled = true;
        } else if (cfg.mbcEnabled) {
            if (!cfg.customMbc.isEmpty()) {
                out.mbcBands.addAll(cfg.customMbc);
            } else if ("night".equals(cfg.mbcMode)) {
                // 夜间均衡：收窄动态范围，低声对白听得清、突发爆炸/重鼓不吵人
                out.mbcBands.add(new float[]{260f,   -26.0f, 3.6f, 5.0f,  90.0f, 10.0f, 0f, 1.2f + driveMk * 0.4f});
                out.mbcBands.add(new float[]{880f,   -28.0f, 3.8f, 6.0f, 100.0f, 10.0f, 0f, 0.6f + driveMk * 0.2f});
                out.mbcBands.add(new float[]{2950f,  -26.0f, 3.8f, 4.0f,  85.0f, 12.0f, 0f, 2.6f + driveMk * 0.5f});
                out.mbcBands.add(new float[]{6400f,  -27.0f, 4.2f, 2.0f,  60.0f,  8.0f, 0f, 0.4f + driveMk * 0.2f});
                out.mbcBands.add(new float[]{24000f, -28.0f, 3.5f, 3.0f,  75.0f,  8.0f, 0f, 0.6f + driveMk * 0.2f});
            } else if ("cinema".equals(cfg.mbcMode)) {
                // 影院对白：突出 880-2950Hz 电影人声，动态压制 1012H 3.0-6.4kHz 尖刺
                out.mbcBands.add(new float[]{260f,   -19.5f, 3.0f, 10.0f, 85.0f,  8.0f, 0f, 2.2f + driveMk * 0.6f});
                out.mbcBands.add(new float[]{880f,   -23.5f, 2.8f,  7.0f, 85.0f,  9.0f, 0f, 0.0f + driveMk * 0.2f});
                out.mbcBands.add(new float[]{2950f,  -21.0f, 2.6f,  4.5f, 80.0f, 11.0f, 0f, 3.4f + driveMk * 0.8f});
                out.mbcBands.add(new float[]{6400f,  -20.0f, 3.2f,  2.2f, 50.0f,  7.0f, 0f, 0.8f + driveMk * 0.3f});
                out.mbcBands.add(new float[]{24000f, -22.0f, 2.4f,  3.5f, 65.0f,  8.0f, 0f, 1.2f + driveMk * 0.4f});
            } else if ("bass".equals(cfg.preset)) {
                // 澎湃低音专用 5 段 MBC：低频 8ms 放过 1216 鼓头瞬态 + +2.8dB 弹性补偿
                out.mbcBands.add(new float[]{260f,   -16.5f, 2.3f, 8.0f, 70.0f,  8.0f, 0f, 2.8f + driveMk * 0.8f});
                out.mbcBands.add(new float[]{880f,   -22.0f, 2.5f, 8.0f, 80.0f,  8.0f, 0f, 0.0f + driveMk * 0.2f});
                out.mbcBands.add(new float[]{2950f,  -16.5f, 2.0f, 6.0f, 75.0f, 10.0f, 0f, 1.8f + driveMk * 0.8f});
                out.mbcBands.add(new float[]{6400f,  -19.0f, 3.0f, 2.2f, 45.0f,  6.0f, 0f, 0.8f + driveMk * 0.4f});
                out.mbcBands.add(new float[]{24000f, -21.0f, 2.0f, 4.0f, 60.0f,  8.0f, 0f, 1.0f + driveMk * 0.5f});
            } else {
                // 标准 5 段软拐点 MBC（第 4 段 2950-6400Hz 针对 1012H 3.15kHz 尖峰与齿音做快速保护）
                out.mbcBands.add(new float[]{260f,   -17.0f, 2.2f, 6.0f, 65.0f,  8.0f, 0f, 1.8f + driveMk * 0.7f});
                out.mbcBands.add(new float[]{880f,   -22.0f, 2.5f, 8.0f, 80.0f,  8.0f, 0f, 0.0f + driveMk * 0.2f});
                out.mbcBands.add(new float[]{2950f,  -16.5f, 2.0f, 6.0f, 75.0f, 10.0f, 0f, 2.2f + driveMk * 1.0f});
                out.mbcBands.add(new float[]{6400f,  -19.0f, 3.0f, 2.2f, 45.0f,  6.0f, 0f, 1.0f + driveMk * 0.5f});
                out.mbcBands.add(new float[]{24000f, -21.0f, 2.0f, 4.0f, 60.0f,  8.0f, 0f, 1.5f + driveMk * 0.6f});
            }
            out.mbcEnabled = !out.mbcBands.isEmpty();
        } else {
            out.mbcEnabled = false;
        }

        // ---- 4. PreEq & PostEq ----
        // 高密度原版图示 EQ（如 FlowMix / AutoEQ 127 段 freq:gain）或关闭平滑时直接 1:1 原样送入 DynamicsProcessing
        boolean rawCustom = isCustomPreset(cfg.preset) && !cfg.customIsPeq && cfg.customFreq.length > 0
                && (!cfg.smoothCustom || cfg.customFreq.length >= 32);
        if (rawCustom) {
            // 原版硬台阶直通模式（便于与 v1.2 A/B 盲听对比）
            out.rawStaircase = true;
            int n = cfg.customFreq.length;
            out.bandCount = n;
            out.binWidthHz = 48000f / ((cfg.frameMs <= 12) ? 512f : (cfg.frameMs >= 30 ? 2048f : 1024f));
            out.cutoffs = Arrays.copyOf(cfg.customFreq, n);
            out.centers = Arrays.copyOf(cfg.customFreq, n);
            out.preCh0 = new float[n];
            out.preCh1 = new float[n];
            out.postCh0 = Arrays.copyOf(cfg.customGain, n);
            out.postCh1 = Arrays.copyOf(cfg.customGain, n);
            return out;
        }

        out.rawStaircase = false;
        FreqGrid grid = new FreqGrid(cfg.frameMs);
        int n = grid.bandCount;
        out.bandCount = n;
        out.binWidthHz = grid.binWidthHz;
        out.cutoffs = grid.cutoffHz;
        out.centers = grid.centerHz;
        out.preCh0 = new float[n];
        out.preCh1 = new float[n];
        out.postCh0 = new float[n];
        out.postCh1 = new float[n];

        float[] customInterp = null;
        if (isCustomPreset(cfg.preset) && cfg.customFreq.length > 0) {
            if (cfg.customIsPeq) {
                customInterp = evalPeqCurve(cfg.customFreq, cfg.customGain, cfg.customQ, cfg.customType, grid.centerHz);
            } else {
                customInterp = buildPchipLogCurve(cfg.customFreq, cfg.customGain, grid.centerHz);
            }
        }

        // 决定 Ch0 与 Ch1 对应的物理喇叭（0=对称/外接, 1=上扬1012H, 2=下扬1216）
        int modeCh0 = (externalRoute || !cfg.asym) ? 0 : (out.swapped ? 2 : 1);
        int modeCh1 = (externalRoute || !cfg.asym) ? 0 : (out.swapped ? 1 : 2);
        out.modeCh0 = modeCh0;
        out.modeCh1 = modeCh1;
        // 1012H vs 1216 宽带灵敏度补偿（横屏 +1.6/-1.4 dB，竖屏正出音实测配平 -0.3/+0.3 dB）
        if (!externalRoute && cfg.asym) {
            float topTrim = out.isLandscape ? 1.6f : -0.3f;
            float botTrim = out.isLandscape ? -1.4f : 0.3f;
            float d0 = (modeCh0 == 1) ? topTrim : ((modeCh0 == 2) ? botTrim : 0f);
            float d1 = (modeCh1 == 1) ? topTrim : ((modeCh1 == 2) ? botTrim : 0f);
            out.inputGainDbCh0 = clamp(out.inputGainDbCh0 + d0, -20f, 14f);
            out.inputGainDbCh1 = clamp(out.inputGainDbCh1 + d1, -20f, 14f);
        }
        out.canUseNative = !(isCustomPreset(cfg.preset) && !cfg.customIsPeq && cfg.customFreq.length > 0);
        out.biquadsCh0 = new ArrayList<>();
        out.biquadsCh1 = new ArrayList<>();
        if (!externalRoute && (customInterp == null || cfg.asym)) {
            appendPreEqBiquads(out.biquadsCh0, modeCh0, cfg.preset, out.isLandscape);
            appendPreEqBiquads(out.biquadsCh1, modeCh1, cfg.preset, out.isLandscape);
        }
        List<float[]> sharedPost = new ArrayList<>();
        if (customInterp != null && cfg.customIsPeq) {
            for (int i = 0; i < cfg.customFreq.length; i++) {
                sharedPost.add(new float[]{cfg.customFreq[i], cfg.customGain[i], cfg.customQ[i], (float) cfg.customType[i]});
            }
        } else if (customInterp == null) {
            appendPostPresetBiquads(sharedPost, cfg.preset);
        }
        if (lowFactor > 0f) {
            sharedPost.add(new float[]{"bass".equals(cfg.preset) ? 165f : 185f,
                    lowFactor * ("bass".equals(cfg.preset) ? 2.2f : 2.5f), 1.1f, 0f});
            sharedPost.add(new float[]{8200f, lowFactor * 1.4f, 1.2f, 0f});
        }
        if (Math.abs(cfg.bassTrim) > 0.01f) sharedPost.add(new float[]{190f, cfg.bassTrim, 1.05f, 0f});
        if (Math.abs(cfg.midTrim) > 0.01f) sharedPost.add(new float[]{2200f, cfg.midTrim, 0.85f, 0f});
        if (Math.abs(cfg.trebleTrim) > 0.01f) sharedPost.add(new float[]{6500f, cfg.trebleTrim, 1.0f, 6f});
        for (float[] b : sharedPost) {
            if (out.biquadsCh0.size() < NATIVE_MAX_BIQUADS) out.biquadsCh0.add(b);
            if (out.biquadsCh1.size() < NATIVE_MAX_BIQUADS) out.biquadsCh1.add(b);
        }
        // v1.1 高音量非对称保护：1012H 高频柔化 + 1216 低频冲程守卫（仅 v160 > 105 线性介入）
        if (hiFactor > 0f && !externalRoute) {
            appendHiVolProtectBiquads(out.biquadsCh0, modeCh0, cfg.preset, hiFactor);
            appendHiVolProtectBiquads(out.biquadsCh1, modeCh1, cfg.preset, hiFactor);
        }

        for (int i = 0; i < n; i++) {
            double f = grid.centerHz[i];

            // PreEq：物理喇叭校正（耳机/外接模式完全直通 0 dB；扬声器下开启校准时自定义槽位同样接入双麦校准）
            if (externalRoute) {
                out.preCh0[i] = 0f;
                out.preCh1[i] = 0f;
            } else if (customInterp != null && !cfg.asym) {
                double hp = clamp((float) hpfDb(f, effHpf), -24f, 12f);
                out.preCh0[i] = (float) hp;
                out.preCh1[i] = (float) hp;
            } else {
                out.preCh0[i] = (float) clamp((float) preEqPhysicalDb(f, modeCh0, effHpf, cfg.preset, out.isLandscape), -24f, 12f);
                out.preCh1[i] = (float) clamp((float) preEqPhysicalDb(f, modeCh1, effHpf, cfg.preset, out.isLandscape), -24f, 12f);
            }

            // PostEq：音乐调音 + ISO-226 音量自适应 + 三频快调
            double post = (customInterp != null) ? customInterp[i] : postEqPresetDb(f, cfg.preset);
            if (lowFactor > 0f) {
                post += lowFactor * (bell(f, "bass".equals(cfg.preset) ? 165.0 : 185.0,
                        "bass".equals(cfg.preset) ? 2.2 : 2.5, 1.1) + bell(f, 8200.0, 1.4, 1.2));
            }
            if (Math.abs(cfg.bassTrim) > 0.01f) {
                post += bell(f, 190.0, cfg.bassTrim, 1.05);
            }
            if (Math.abs(cfg.midTrim) > 0.01f) {
                post += bell(f, 2200.0, cfg.midTrim, 0.85);
            }
            if (Math.abs(cfg.trebleTrim) > 0.01f) {
                post += highShelf(f, 6500.0, cfg.trebleTrim, 1.0);
            }
            double post0 = post + ((hiFactor > 0f && !externalRoute) ? hiVolProtectDb(f, modeCh0, cfg.preset, hiFactor) : 0.0);
            double post1 = post + ((hiFactor > 0f && !externalRoute) ? hiVolProtectDb(f, modeCh1, cfg.preset, hiFactor) : 0.0);
            out.postCh0[i] = (float) clamp((float) post0, -18f, 14f);
            out.postCh1[i] = (float) clamp((float) post1, -18f, 14f);
        }
        return out;
    }

    /** v1.1 高音量非对称保护（原生 IIR Biquad）：1012H 齿音柔化 + 1216 低频冲程守卫 */
    static void appendHiVolProtectBiquads(List<float[]> dst, int speakerMode, String preset, float hiFactor) {
        if (hiFactor <= 0f) return;
        boolean isBass = "bass".equals(preset);
        boolean isPunch = "punch".equals(preset);
        if (speakerMode == 1) {
            float hfCut = isPunch ? -2.8f : (isBass ? -1.2f : -2.0f);
            if (dst.size() < NATIVE_MAX_BIQUADS) dst.add(new float[]{9200f, hiFactor * hfCut, 1.15f, 0f});
        } else if (speakerMode == 2) {
            if (isBass) {
                if (dst.size() < NATIVE_MAX_BIQUADS) dst.add(new float[]{145f, -3.8f * hiFactor, 1.00f, 0f});
                if (dst.size() < NATIVE_MAX_BIQUADS) dst.add(new float[]{230f, -1.2f * hiFactor, 1.20f, 0f});
            } else {
                if (dst.size() < NATIVE_MAX_BIQUADS) dst.add(new float[]{175f, -2.4f * hiFactor, 1.10f, 0f});
            }
            float hfCut = isPunch ? -1.2f : -0.8f;
            if (dst.size() < NATIVE_MAX_BIQUADS) dst.add(new float[]{8500f, hiFactor * hfCut, 1.30f, 0f});
        } else {
            if (isBass) {
                if (dst.size() < NATIVE_MAX_BIQUADS) dst.add(new float[]{145f, -3.8f * hiFactor, 1.00f, 0f});
                if (dst.size() < NATIVE_MAX_BIQUADS) dst.add(new float[]{230f, -1.2f * hiFactor, 1.20f, 0f});
            } else {
                if (dst.size() < NATIVE_MAX_BIQUADS) dst.add(new float[]{175f, -2.4f * hiFactor, 1.10f, 0f});
            }
            float hfCut = isPunch ? -2.0f : (isBass ? -1.0f : -1.4f);
            if (dst.size() < NATIVE_MAX_BIQUADS) dst.add(new float[]{8900f, hiFactor * hfCut, 1.20f, 0f});
        }
    }

    static double hiVolProtectDb(double f, int speakerMode, String preset, float hiFactor) {
        if (hiFactor <= 0f) return 0.0;
        boolean isBass = "bass".equals(preset);
        boolean isPunch = "punch".equals(preset);
        if (speakerMode == 1) {
            double hfCut = isPunch ? -2.8 : (isBass ? -1.2 : -2.0);
            return hiFactor * bell(f, 9200.0, hfCut, 1.15);
        } else if (speakerMode == 2) {
            double lf = isBass
                    ? (bell(f, 145.0, -3.8, 1.00) + bell(f, 230.0, -1.2, 1.20))
                    : bell(f, 175.0, -2.4, 1.10);
            double hfCut = isPunch ? -1.2 : -0.8;
            return hiFactor * (lf + bell(f, 8500.0, hfCut, 1.30));
        } else {
            double lf = isBass
                    ? (bell(f, 145.0, -3.8, 1.00) + bell(f, 230.0, -1.2, 1.20))
                    : bell(f, 175.0, -2.4, 1.10);
            double hfCut = isPunch ? -2.0 : (isBass ? -1.0 : -1.4);
            return hiFactor * (lf + bell(f, 8900.0, hfCut, 1.20));
        }
    }

    // -------------------------------------------------------------------------
    // DynamicsProcessing 构建与零爆音热更新
    // -------------------------------------------------------------------------
    static DynamicsProcessing buildEffect(ComputedDsp d) {
        int bands = Math.max(1, Math.min(MAX_ENGINE_BANDS, d.bandCount));
        int mbcN = d.mbcEnabled ? d.mbcBands.size() : 0;

        DynamicsProcessing.Config.Builder bb = new DynamicsProcessing.Config.Builder(
                DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
                CHANNELS,
                true, bands,
                mbcN > 0, mbcN,
                true, bands,
                d.limEnabled);
        bb.setPreferredFrameDuration((float) d.frameMs);

        for (int c = 0; c < CHANNELS; c++) {
            float chInGain = (c == 0) ? d.inputGainDbCh0 : d.inputGainDbCh1;
            DynamicsProcessing.Channel ch = new DynamicsProcessing.Channel(
                    chInGain, true, bands, mbcN > 0, mbcN, true, bands, d.limEnabled);

            float[] pre = (c == 0) ? d.preCh0 : d.preCh1;
            float[] post = (c == 0) ? d.postCh0 : d.postCh1;
            ch.getPreEq().setEnabled(true);
            ch.getPostEq().setEnabled(true);
            for (int i = 0; i < bands; i++) {
                ch.getPreEq().setBand(i, new DynamicsProcessing.EqBand(true, d.cutoffs[i], pre[i]));
                ch.getPostEq().setBand(i, new DynamicsProcessing.EqBand(true, d.cutoffs[i], post[i]));
            }
            if (mbcN > 0) {
                ch.getMbc().setEnabled(true);
                for (int i = 0; i < mbcN; i++) {
                    float[] m = d.mbcBands.get(i);
                    ch.getMbc().setBand(i, new DynamicsProcessing.MbcBand(
                            true, m[0], m[3], m[4], m[2], m[1],
                            m[5], -70f, 1f, m[6], m[7]));
                }
            }
            if (d.limEnabled) {
                ch.getLimiter().setEnabled(true);
                ch.getLimiter().setLinkGroup(0); // 立体声联动，防声像偏移
                ch.getLimiter().setAttackTime(d.limAttackMs);
                ch.getLimiter().setReleaseTime(d.limReleaseMs);
                ch.getLimiter().setRatio(d.limRatio);
                ch.getLimiter().setThreshold(d.limThresholdDb);
                ch.getLimiter().setPostGain(d.limPostGainDb);
            }
            bb.setChannelTo(c, ch);
        }
        return new DynamicsProcessing(0, SESSION, bb.build());
    }

    /** 同结构下原地热更新变化参数（差分发送，无需 release/new，完全无爆音中断） */
    static void updateEffectInPlace(DynamicsProcessing dp, ComputedDsp prev, ComputedDsp d) {
        int bands = d.bandCount;
        int mbcN = d.mbcEnabled ? d.mbcBands.size() : 0;
        for (int c = 0; c < CHANNELS; c++) {
            float chIn = (c == 0) ? d.inputGainDbCh0 : d.inputGainDbCh1;
            float pIn = (prev == null) ? Float.NaN : ((c == 0) ? prev.inputGainDbCh0 : prev.inputGainDbCh1);
            if (prev == null || Math.abs(pIn - chIn) > 0.01f) {
                dp.setInputGainbyChannel(c, chIn);
            }
            float[] pre = (c == 0) ? d.preCh0 : d.preCh1;
            float[] post = (c == 0) ? d.postCh0 : d.postCh1;
            float[] pPre = (prev == null) ? null : ((c == 0) ? prev.preCh0 : prev.preCh1);
            float[] pPost = (prev == null) ? null : ((c == 0) ? prev.postCh0 : prev.postCh1);
            for (int i = 0; i < bands; i++) {
                if (pPre == null || Math.abs(pPre[i] - pre[i]) > 0.02f || Math.abs(prev.cutoffs[i] - d.cutoffs[i]) > 0.5f) {
                    dp.setPreEqBandByChannelIndex(c, i, new DynamicsProcessing.EqBand(true, d.cutoffs[i], pre[i]));
                }
                if (pPost == null || Math.abs(pPost[i] - post[i]) > 0.02f || Math.abs(prev.cutoffs[i] - d.cutoffs[i]) > 0.5f) {
                    dp.setPostEqBandByChannelIndex(c, i, new DynamicsProcessing.EqBand(true, d.cutoffs[i], post[i]));
                }
            }
            for (int i = 0; i < mbcN; i++) {
                float[] m = d.mbcBands.get(i);
                float[] pm = (prev != null && prev.mbcBands != null && i < prev.mbcBands.size()) ? prev.mbcBands.get(i) : null;
                boolean mbcDiff = (pm == null);
                if (!mbcDiff) {
                    for (int k = 0; k < m.length; k++) {
                        if (Math.abs(pm[k] - m[k]) > 0.02f) { mbcDiff = true; break; }
                    }
                }
                if (mbcDiff) {
                    dp.setMbcBandByChannelIndex(c, i, new DynamicsProcessing.MbcBand(
                            true, m[0], m[3], m[4], m[2], m[1],
                            m[5], -70f, 1f, m[6], m[7]));
                }
            }
            if (d.limEnabled && (prev == null || Math.abs(prev.limThresholdDb - d.limThresholdDb) > 0.02f
                    || Math.abs(prev.limRatio - d.limRatio) > 0.05f
                    || Math.abs(prev.limPostGainDb - d.limPostGainDb) > 0.02f)) {
                dp.setLimiterByChannelIndex(c, new DynamicsProcessing.Limiter(
                        true, true, 0, d.limAttackMs, d.limReleaseMs,
                        d.limRatio, d.limThresholdDb, d.limPostGainDb));
            }
        }
    }

    // -------------------------------------------------------------------------
    // 原生 C++ 时域低延迟 AIDL 引擎桥接 (libspkeqaidl.so, 1.5 ms 前瞻限幅)
    // -------------------------------------------------------------------------
    static final class NativeBackend {
        AudioEffect effect = null;
        int seq = 0;
        int failStreak = 0;
        long lastQueryMs = 0;
        boolean cachedRegistered = false;
        long retryAfterMs = 0;
        String lastError = "";

        boolean isRegistered(boolean force) {
            long now = System.currentTimeMillis();
            if (!force && now - lastQueryMs < 8000L) return cachedRegistered;
            lastQueryMs = now;
            try {
                AudioEffect.Descriptor[] list = AudioEffect.queryEffects();
                boolean found = false;
                if (list != null) {
                    for (AudioEffect.Descriptor d : list) {
                        if (d != null && NATIVE_IMPL_UUID.equals(d.uuid)) {
                            found = true;
                            break;
                        }
                    }
                }
                if (found != cachedRegistered) {
                    cachedRegistered = found;
                    if (found) {
                        failStreak = 0;
                        retryAfterMs = 0;
                    }
                }
            } catch (Throwable t) {
                cachedRegistered = false;
            }
            return cachedRegistered;
        }

        static int fnv1a32(byte[] data, int len) {
            int h = 0x811c9dc5;
            for (int i = 0; i < len; i++) {
                h ^= (data[i] & 0xff);
                h *= 0x01000193;
            }
            return h;
        }

        static byte[] encodeParams(EngineConfig cfg, ComputedDsp d, int seqNum) {
            ByteBuffer bb = ByteBuffer.allocate(NATIVE_PARAM_BYTES).order(ByteOrder.LITTLE_ENDIAN);
            int flags = 1; // SPKEQ_FLAG_ENABLED
            if (d.mbcEnabled && d.mbcBands != null && !d.mbcBands.isEmpty()) flags |= (1 << 1);
            if (d.limEnabled) flags |= (1 << 2);
            if (d.isLandscape) flags |= (1 << 3);

            bb.putInt(0x53504B34); // "SPK4" (xaga 1012H + 1216)
            bb.putInt(2);          // version 2
            bb.putInt(seqNum);
            bb.putInt(flags);

            bb.putFloat(d.inputGainDbCh0);
            bb.putFloat(d.inputGainDbCh1);
            float hpL = (float) effectiveUnitHpf(d.effectiveHpfHz, d.modeCh0);
            float hpR = (float) effectiveUnitHpf(d.effectiveHpfHz, d.modeCh1);
            bb.putFloat(hpL);
            bb.putFloat(hpR);

            float vb = d.externalRoute ? 0f : clamp(cfg.vbass / 100f, 0f, 1f);
            // 高音量自动收敛虚拟低音，协同杜比 virtual-bass 防过载
            if (d.hiFactor > 0f) vb *= (1f - 0.45f * d.hiFactor);
            float vbWL = d.externalRoute ? 0f : ((d.modeCh0 == 1) ? 0.25f : 1.0f);
            float vbWR = d.externalRoute ? 0f : ((d.modeCh1 == 1) ? 0.25f : 1.0f);
            bb.putFloat(vb);
            bb.putFloat(vbWL);
            bb.putFloat(vbWR);
            bb.putFloat(d.isLandscape ? clamp(cfg.width / 100f, 0f, 1f) : 0f);
            bb.putFloat(d.limThresholdDb);
            bb.putFloat(d.limAttackMs);
            bb.putFloat(d.limReleaseMs);
            bb.putFloat(d.limRatio);
            // 1012H 上扬冲程天花板更严，1216 下扬余量更大
            float ceilL = d.externalRoute ? (d.limEnabled ? -0.3f : 0.0f) : ((d.modeCh0 == 1) ? (-1.5f - 1.5f * d.hiFactor) : (-0.4f - 0.8f * d.hiFactor));
            float ceilR = d.externalRoute ? (d.limEnabled ? -0.3f : 0.0f) : ((d.modeCh1 == 1) ? (-1.5f - 1.5f * d.hiFactor) : (-0.4f - 0.8f * d.hiFactor));
            bb.putFloat(ceilL);
            bb.putFloat(ceilR);

            List<float[]> eqL = (d.biquadsCh0 != null) ? d.biquadsCh0 : Collections.emptyList();
            List<float[]> eqR = (d.biquadsCh1 != null) ? d.biquadsCh1 : Collections.emptyList();
            int nL = Math.min(eqL.size(), NATIVE_MAX_BIQUADS);
            int nR = Math.min(eqR.size(), NATIVE_MAX_BIQUADS);
            int nM = (d.mbcEnabled && d.mbcBands != null) ? Math.min(d.mbcBands.size(), NATIVE_MAX_MBC) : 0;
            bb.putInt(nL);
            bb.putInt(nR);
            bb.putInt(nM);
            bb.putInt(0);

            for (int i = 0; i < NATIVE_MAX_BIQUADS; i++) {
                if (i < nL) {
                    float[] b = eqL.get(i);
                    bb.putFloat(b[0]); bb.putFloat(b[1]); bb.putFloat(b[2]); bb.putInt((int) b[3]);
                } else {
                    bb.putFloat(0f); bb.putFloat(0f); bb.putFloat(1f); bb.putInt(0);
                }
            }
            for (int i = 0; i < NATIVE_MAX_BIQUADS; i++) {
                if (i < nR) {
                    float[] b = eqR.get(i);
                    bb.putFloat(b[0]); bb.putFloat(b[1]); bb.putFloat(b[2]); bb.putInt((int) b[3]);
                } else {
                    bb.putFloat(0f); bb.putFloat(0f); bb.putFloat(1f); bb.putInt(0);
                }
            }
            for (int i = 0; i < NATIVE_MAX_MBC; i++) {
                if (i < nM) {
                    float[] m = d.mbcBands.get(i);
                    for (int k = 0; k < 8; k++) bb.putFloat(m[k]);
                } else {
                    for (int k = 0; k < 8; k++) bb.putFloat(0f);
                }
            }
            byte[] arr = bb.array();
            int crc = fnv1a32(arr, NATIVE_PARAM_BYTES - 4);
            bb.putInt(crc);
            return arr;
        }

        boolean writeParams(EngineConfig cfg, ComputedDsp d) {
            try {
                File out = new File(NATIVE_PARAMS_PATH);
                File parent = out.getParentFile();
                if (parent == null) {
                    lastError = "no_vendor_audio_dir";
                    return false;
                }
                if (!parent.isDirectory()) {
                    parent.mkdirs();
                    try { android.system.Os.chmod(parent.getAbsolutePath(), 0755); } catch (Throwable ignored) {}
                }
                if (!parent.isDirectory()) {
                    lastError = "no_vendor_audio_dir";
                    return false;
                }
                int nextSeq = ++seq;
                if (nextSeq <= 0) nextSeq = seq = 1;
                byte[] payload = encodeParams(cfg, d, nextSeq);
                File tmp = new File(NATIVE_PARAMS_PATH + ".tmp");
                try (FileOutputStream fos = new FileOutputStream(tmp)) {
                    fos.write(payload);
                    fos.getFD().sync();
                }
                try { android.system.Os.chmod(tmp.getAbsolutePath(), 0644); } catch (Throwable ignored) {}
                try { android.system.Os.chown(tmp.getAbsolutePath(), 1041, 1005); } catch (Throwable ignored) {}
                if (!tmp.renameTo(out)) {
                    try (FileOutputStream fos = new FileOutputStream(out)) {
                        fos.write(payload);
                        fos.getFD().sync();
                    }
                    try { android.system.Os.chmod(out.getAbsolutePath(), 0644); } catch (Throwable ignored) {}
                    try { android.system.Os.chown(out.getAbsolutePath(), 1041, 1005); } catch (Throwable ignored) {}
                    tmp.delete();
                }
                return true;
            } catch (Throwable t) {
                lastError = t.getClass().getSimpleName() + ":" + t.getMessage();
                return false;
            }
        }

        boolean canAttempt(EngineConfig cfg, ComputedDsp d) {
            if (!"auto".equals(cfg.engineMode)) return false;
            if (!d.canUseNative || d.rawStaircase) return false;
            if (new File(NATIVE_DISABLED_FLAG).exists()) return false;
            if (failStreak >= 2 && System.currentTimeMillis() < retryAfterMs) return false;
            return isRegistered(effect == null && failStreak == 0);
        }

        boolean attach(EngineConfig cfg, ComputedDsp d) {
            release();
            if (!writeParams(cfg, d)) {
                recordFailure("writeParams:" + lastError);
                return false;
            }
            try {
                Constructor<AudioEffect> ctor = AudioEffect.class.getConstructor(
                        UUID.class, UUID.class, int.class, int.class);
                AudioEffect fx = ctor.newInstance(NATIVE_TYPE_UUID, NATIVE_IMPL_UUID, 0, SESSION);
                int rc = fx.setEnabled(true);
                if (rc != AudioEffect.SUCCESS) {
                    fx.release();
                    recordFailure("setEnabled=" + rc);
                    return false;
                }
                effect = fx;
                failStreak = 0;
                lastError = "";
                return true;
            } catch (Throwable t) {
                Throwable cause = (t.getCause() != null) ? t.getCause() : t;
                recordFailure(cause.getClass().getSimpleName() + ":" + cause.getMessage());
                return false;
            }
        }

        boolean update(EngineConfig cfg, ComputedDsp d) {
            return writeParams(cfg, d);
        }

        boolean isHealthy() {
            if (effect == null) return false;
            try {
                return effect.getEnabled() && effect.hasControl();
            } catch (Throwable t) {
                return false;
            }
        }

        void recordFailure(String msg) {
            lastError = msg;
            failStreak++;
            retryAfterMs = System.currentTimeMillis() + (failStreak >= 2 ? 30000L : 3000L);
            log("原生引擎暂不可用 (" + msg + ")，自动回退兼容 FFT 引擎");
        }

        void release() {
            if (effect != null) {
                try { effect.setEnabled(false); } catch (Throwable ignored) {}
                try { effect.release(); } catch (Throwable ignored) {}
                effect = null;
            }
        }
    }

    // -------------------------------------------------------------------------
    // 系统探测（路由 + 媒体音量 + 屏幕旋转 + 活跃播放应用），反射句柄全部缓存
    // -------------------------------------------------------------------------
    static final class DeviceProbe {
        android.content.Context sysContext;
        PackageManager pm;
        Object audioManager;
        Object mediaAttrs;
        Method mGetDevicesForAttr;
        Method mGetStreamVolume;
        Method mGetStreamMaxVolume;
        Method mSetStreamVolume;
        Method mGetMode;
        Method mGetActivePlaybackConfigs;
        Method mGetDevices;
        Method mSetParameters;
        Method mGetParameters;
        Method mDevGetType;
        Method mDevInfoGetType;
        Method mDevInfoGetProductName;
        Method mApcGetClientUid;

        // 有线 3.5mm + USB-C 小尾巴 MTK Hi-Fi 防重采样状态与实时采样率遥测
        boolean wiredHiFiOn = false;
        int wiredSampleRate = 0;
        int wiredBits = 0;
        String wiredFormat = "";
        long lastWiredProbeMs = 0L;
        String cachedDevName = "";
        int cachedDevRoute = -999;
        long lastDevNameMs = 0L;
        Method mApcGetPlayerState;
        Method mApcGetAudioAttributes;
        Method mAaGetUsage;
        boolean apcMethodsChecked = false;

        final Map<Integer, String[]> uidPkgCache = new HashMap<>();
        long lastUidCacheClearMs = 0;

        Object displayObj;
        Method mGetRotation;
        boolean inited = false;

        void init() {
            if (inited) return;
            inited = true;
            try { android.os.Looper.prepare(); } catch (Throwable ignored) {}
            try {
                Class<?> atCls = Class.forName("android.app.ActivityThread");
                Object at = atCls.getMethod("systemMain").invoke(null);
                android.content.Context ctx =
                        (android.content.Context) atCls.getMethod("getSystemContext").invoke(at);
                sysContext = ctx;
                try { pm = ctx.getPackageManager(); } catch (Throwable ignored) {}

                audioManager = ctx.getSystemService(android.content.Context.AUDIO_SERVICE);
                if (audioManager != null) {
                    Class<?> aaCls = Class.forName("android.media.AudioAttributes");
                    mGetDevicesForAttr = audioManager.getClass().getMethod("getDevicesForAttributes", aaCls);
                    mGetStreamVolume = audioManager.getClass().getMethod("getStreamVolume", int.class);
                    mGetStreamMaxVolume = audioManager.getClass().getMethod("getStreamMaxVolume", int.class);
                    try {
                        mSetStreamVolume = audioManager.getClass().getMethod("setStreamVolume", int.class, int.class, int.class);
                    } catch (Throwable ignored) {}
                    try {
                        mGetMode = audioManager.getClass().getMethod("getMode");
                    } catch (Throwable ignored) {}
                    try {
                        mGetActivePlaybackConfigs = audioManager.getClass().getMethod("getActivePlaybackConfigurations");
                    } catch (Throwable ignored) {}
                    try {
                        mGetDevices = audioManager.getClass().getMethod("getDevices", int.class);
                    } catch (Throwable ignored) {}
                    try {
                        mSetParameters = audioManager.getClass().getMethod("setParameters", String.class);
                    } catch (Throwable ignored) {}
                    try {
                        mGetParameters = audioManager.getClass().getMethod("getParameters", String.class);
                    } catch (Throwable ignored) {}

                    Object b = Class.forName("android.media.AudioAttributes$Builder").getConstructor().newInstance();
                    b = b.getClass().getMethod("setUsage", int.class).invoke(b, 1);       // USAGE_MEDIA
                    b = b.getClass().getMethod("setContentType", int.class).invoke(b, 2); // CONTENT_TYPE_MUSIC
                    mediaAttrs = b.getClass().getMethod("build").invoke(b);
                }

                // 屏幕旋转探测（用于 180°/270° 声道自动镜像补偿）
                try {
                    Object dm = ctx.getSystemService(android.content.Context.DISPLAY_SERVICE);
                    if (dm != null) {
                        displayObj = dm.getClass().getMethod("getDisplay", int.class).invoke(dm, 0);
                        if (displayObj != null) {
                            mGetRotation = displayObj.getClass().getMethod("getRotation");
                        }
                    }
                } catch (Throwable ignored) {}

                log("probe ready (AudioManager=" + (audioManager != null)
                        + ", Display=" + (displayObj != null)
                        + ", AppMatch=" + (mGetActivePlaybackConfigs != null && pm != null) + ")");
            } catch (Throwable t) {
                Throwable c = t;
                while (c.getCause() != null) c = c.getCause();
                log("probe init 失败: " + c.getClass().getSimpleName() + ": " + c.getMessage());
            }
        }

        String[] packagesForUid(int uid) {
            if (pm == null || uid <= 0) return null;
            long now = System.currentTimeMillis();
            if (now - lastUidCacheClearMs > 60000L || uidPkgCache.size() > 256) {
                uidPkgCache.clear();
                lastUidCacheClearMs = now;
            }
            if (uidPkgCache.containsKey(uid)) {
                return uidPkgCache.get(uid);
            }
            try {
                String[] pkgs = pm.getPackagesForUid(uid);
                uidPkgCache.put(uid, pkgs);
                return pkgs;
            } catch (Throwable t) {
                return null;
            }
        }

        /** 检测当前正在发声（PLAYER_STATE_STARTED=2）且命中用户规则的应用；无规则时零开销直接跳过 */
        AppRule findActiveMatchedRule(Map<String, AppRule> rules) {
            if (rules == null || rules.isEmpty()) return null;
            if (!inited) init();
            if (audioManager == null || mGetActivePlaybackConfigs == null || pm == null) return null;
            try {
                List<?> configs = (List<?>) mGetActivePlaybackConfigs.invoke(audioManager);
                if (configs == null || configs.isEmpty()) return null;
                AppRule fallback = null;
                for (Object apc : configs) {
                    if (apc == null) continue;
                    if (!apcMethodsChecked) {
                        apcMethodsChecked = true;
                        Class<?> cls = apc.getClass();
                        try { mApcGetClientUid = cls.getMethod("getClientUid"); } catch (Throwable ignored) {}
                        try { mApcGetPlayerState = cls.getMethod("getPlayerState"); } catch (Throwable ignored) {}
                        try { mApcGetAudioAttributes = cls.getMethod("getAudioAttributes"); } catch (Throwable ignored) {}
                    }
                    if (mApcGetClientUid == null || mApcGetPlayerState == null) return null;
                    int state = ((Integer) mApcGetPlayerState.invoke(apc)).intValue();
                    if (state != 2) continue; // 仅匹配 PLAYER_STATE_STARTED (2)

                    int usage = 1;
                    if (mApcGetAudioAttributes != null) {
                        Object aa = mApcGetAudioAttributes.invoke(apc);
                        if (aa != null) {
                            if (mAaGetUsage == null) {
                                try { mAaGetUsage = aa.getClass().getMethod("getUsage"); } catch (Throwable ignored) {}
                            }
                            if (mAaGetUsage != null) {
                                usage = ((Integer) mAaGetUsage.invoke(aa)).intValue();
                            }
                        }
                    }
                    // 忽略短促按键音(13)、辅助提示(11)、通知提示音(5/7/8/9/10)，避免打断正在播放的音乐音效
                    if (usage == 13 || usage == 11 || usage == 5
                            || (usage >= 7 && usage <= 10)) {
                        continue;
                    }

                    int uid = ((Integer) mApcGetClientUid.invoke(apc)).intValue();
                    String[] pkgs = packagesForUid(uid);
                    if (pkgs == null) continue;
                    for (String pkg : pkgs) {
                        AppRule r = rules.get(pkg);
                        if (r != null) {
                            if (usage == 1 || usage == 14) { // USAGE_MEDIA / USAGE_GAME 最高优先级
                                return r;
                            }
                            if (fallback == null) fallback = r;
                        }
                    }
                }
                return fallback;
            } catch (Throwable t) {
                return null;
            }
        }

        int routeType() {
            if (!inited) init();
            if (audioManager == null || mGetDevicesForAttr == null || mediaAttrs == null) return -1;
            try {
                List<?> devs = (List<?>) mGetDevicesForAttr.invoke(audioManager, mediaAttrs);
                if (devs == null || devs.isEmpty()) return -1;
                Object d0 = devs.get(0);
                if (mDevGetType == null) mDevGetType = d0.getClass().getMethod("getType");
                return ((Integer) mDevGetType.invoke(d0)).intValue();
            } catch (Throwable t) {
                return -1;
            }
        }

        private static boolean isGenericPhoneLabel(String s) {
            if (s == null) return true;
            String t = s.trim();
            if (t.isEmpty()) return true;
            String tl = t.toLowerCase(Locale.US);
            if ("xaga".equals(tl) || "xagapro".equals(tl) || "xagain".equals(tl)
                    || "usb-audio".equals(tl) || "usb audio".equals(tl)
                    || "mt6895-mt6368".equals(tl)) return true;
            String model = android.os.Build.MODEL;
            if (model != null && !model.isEmpty() && t.equalsIgnoreCase(model.trim())) return true;
            String dev = android.os.Build.DEVICE;
            if (dev != null && !dev.isEmpty() && t.equalsIgnoreCase(dev.trim())) return true;
            String prod = android.os.Build.PRODUCT;
            if (prod != null && !prod.isEmpty() && t.equalsIgnoreCase(prod.trim())) return true;
            return false;
        }

        private String queryAudioDeviceProductName(int routeType) {
            if (!inited) init();
            if (audioManager == null || mGetDevices == null) return "";
            try {
                Object arrObj = mGetDevices.invoke(audioManager, 2); // GET_DEVICES_OUTPUTS = 2
                if (!(arrObj instanceof Object[])) return "";
                Object[] arr = (Object[]) arrObj;
                for (Object di : arr) {
                    if (di == null) continue;
                    if (mDevInfoGetType == null) {
                        mDevInfoGetType = di.getClass().getMethod("getType");
                    }
                    if (mDevInfoGetProductName == null) {
                        mDevInfoGetProductName = di.getClass().getMethod("getProductName");
                    }
                    int t = ((Integer) mDevInfoGetType.invoke(di)).intValue();
                    boolean match = (t == routeType)
                            || ((routeType == 11 || routeType == 22) && (t == 11 || t == 22));
                    if (!match) continue;
                    Object pn = mDevInfoGetProductName.invoke(di);
                    if (pn != null) {
                        String s = pn.toString().trim();
                        if (!isGenericPhoneLabel(s)) return s;
                    }
                }
            } catch (Throwable ignored) {}
            return "";
        }

        private static String readUsbAlsaName() {
            // 优先读取 /proc/asound/card*/stream0 首行（USB 小尾巴真实厂商/型号名，零 fork）
            for (int c = 1; c <= 6; c++) {
                File f = new File("/proc/asound/card" + c + "/stream0");
                if (!f.exists()) continue;
                String txt = readText(f.getAbsolutePath());
                if (txt == null) continue;
                String[] lines = txt.split("\n");
                if (lines.length > 0) {
                    String first = lines[0].trim();
                    int atIdx = first.indexOf(" at usb-");
                    if (atIdx > 0) first = first.substring(0, atIdx).trim();
                    if (!first.isEmpty() && !isGenericPhoneLabel(first)) {
                        return first;
                    }
                }
            }
            // 回退读取 /proc/asound/cards 中非主卡名称
            String cards = readText("/proc/asound/cards");
            if (cards != null) {
                for (String line : cards.split("\n")) {
                    String tr = line.trim();
                    if (tr.isEmpty() || tr.startsWith("0 ")) continue;
                    int dash = tr.indexOf(" - ");
                    if (dash > 0) {
                        String nm = tr.substring(dash + 3).trim();
                        if (!nm.isEmpty() && !isGenericPhoneLabel(nm)) return nm;
                    }
                }
            }
            return "";
        }

        /** 解析当前活跃输出设备的真实名称（蓝牙耳机 / USB 小尾巴 / 3.5mm 自定义或默认 / 扬声器） */
        String resolveDeviceName(int routeType, BtCodecProbe btCodec, String customWiredName, boolean isXaga) {
            long now = System.currentTimeMillis();
            boolean isBt = (routeType == 8 || routeType == 26 || routeType == 27 || routeType == 7);
            if (isBt && btCodec != null && btCodec.deviceName != null && !btCodec.deviceName.trim().isEmpty()) {
                cachedDevRoute = routeType;
                cachedDevName = btCodec.deviceName.trim();
                lastDevNameMs = now;
                return cachedDevName;
            }
            if ((routeType == 3 || routeType == 4) && customWiredName != null && !customWiredName.trim().isEmpty()) {
                cachedDevRoute = routeType;
                cachedDevName = customWiredName.trim();
                lastDevNameMs = now;
                return cachedDevName;
            }
            if (routeType == cachedDevRoute && !cachedDevName.isEmpty() && (now - lastDevNameMs < 2500L)) {
                return cachedDevName;
            }
            String resolved = "";
            if (routeType == TYPE_BUILTIN_SPEAKER || routeType == TYPE_BUILTIN_SPEAKER_SAFE || routeType == -1) {
                resolved = isXaga ? "双扬声器 (1012H + 1216)" : "内置扬声器";
            } else if (isBt) {
                resolved = queryAudioDeviceProductName(routeType);
                if (resolved.isEmpty()) resolved = "蓝牙音频设备";
            } else if (routeType == 11 || routeType == 22 || routeType == 12) {
                resolved = readUsbAlsaName();
                if (resolved.isEmpty()) resolved = queryAudioDeviceProductName(routeType);
                if (resolved.isEmpty()) resolved = "USB DAC 小尾巴";
            } else if (routeType == 3) {
                resolved = queryAudioDeviceProductName(routeType);
                if (resolved.isEmpty()) resolved = isXaga ? "3.5mm 带麦耳机 (MT6368)" : "3.5mm 带麦耳机";
            } else if (routeType == 4) {
                resolved = queryAudioDeviceProductName(routeType);
                if (resolved.isEmpty()) resolved = isXaga ? "3.5mm 有线耳机 (MT6368)" : "3.5mm 有线耳机";
            } else if (routeType == 1) {
                resolved = "听筒";
            } else {
                resolved = queryAudioDeviceProductName(routeType);
                if (resolved.isEmpty()) resolved = routeName(routeType);
            }
            cachedDevRoute = routeType;
            cachedDevName = resolved;
            lastDevNameMs = now;
            return resolved;
        }

        private static int safeInt(String s, int def) {
            if (s == null) return def;
            try { return Integer.parseInt(s.trim()); } catch (Throwable t) { return def; }
        }

        int mtkHiFiSupport = -1; // -1=未探测, 0=不支持, 1=支持

        private boolean checkMtkHiFiSupport() {
            if (mtkHiFiSupport >= 0) return mtkHiFiSupport == 1;
            boolean ok = false;
            try {
                Class<?> sp = Class.forName("android.os.SystemProperties");
                Method mGet = sp.getMethod("get", String.class, String.class);
                String prop = String.valueOf(mGet.invoke(null, "ro.vendor.mtk_hifiaudio_support", "")).trim();
                if ("1".equals(prop) || "true".equalsIgnoreCase(prop) || "yes".equalsIgnoreCase(prop)) {
                    ok = true;
                }
            } catch (Throwable ignored) {}
            if (!ok && audioManager != null && mGetParameters != null) {
                try {
                    Object res = mGetParameters.invoke(audioManager, "hifi_state");
                    if (res != null && res.toString().contains("hifi_state=")) {
                        ok = true;
                    }
                } catch (Throwable ignored) {}
            }
            mtkHiFiSupport = ok ? 1 : 0;
            if (!ok) {
                log("WIRED_HIFI 当前 ROM/HAL 未暴露 MTK hifi_state，跳过 setParameters，仅保留实时采样率探测");
            }
            return ok;
        }

        /** 同步有线 3.5mm / USB 小尾巴 MTK Hi-Fi 防重采样状态（hifi_state），并探测实时硬件采样率 */
        boolean syncWiredHiFi(int routeType, boolean inCallOrVoip, boolean force) {
            if (!inited) init();
            boolean isWiredOrUsb = (routeType == 3 || routeType == 4 || routeType == 11 || routeType == 22);
            boolean wantHiFi = isWiredOrUsb && !inCallOrVoip;
            boolean changed = false;

            if (audioManager != null && mSetParameters != null && checkMtkHiFiSupport()
                    && (force || wantHiFi != wiredHiFiOn)) {
                try {
                    mSetParameters.invoke(audioManager, wantHiFi ? "hifi_state=1" : "hifi_state=0");
                    wiredHiFiOn = wantHiFi;
                    changed = true;
                    log("WIRED_HIFI " + (wantHiFi ? "开启防重采样 (hifi_state=1)" : "恢复默认 (hifi_state=0)")
                            + " route=" + routeName(routeType));
                } catch (Throwable t) {
                    log("WIRED_HIFI setParameters 异常: " + t.getClass().getSimpleName());
                }
            } else if (!wantHiFi && wiredHiFiOn) {
                wiredHiFiOn = false;
                changed = true;
            }

            long now = System.currentTimeMillis();
            if (!isWiredOrUsb) {
                if (wiredSampleRate != 0 || wiredBits != 0 || !wiredFormat.isEmpty()) {
                    wiredSampleRate = 0;
                    wiredBits = 0;
                    wiredFormat = "";
                    changed = true;
                }
                return changed;
            }

            if (!force && (now - lastWiredProbeMs < 1800L)) return changed;
            lastWiredProbeMs = now;

            int newSr = 0;
            int newBits = 0;
            String newFmt = "";

            // 1) USB DAC 优先读取 /proc/asound/card*/stream0 实时运行采样率与位深
            if (routeType == 11 || routeType == 22) {
                for (int c = 1; c <= 6 && newSr == 0; c++) {
                    String txt = readText("/proc/asound/card" + c + "/stream0");
                    if (txt == null) continue;
                    boolean running = false;
                    for (String raw : txt.split("\n")) {
                        String l = raw.trim();
                        if (l.startsWith("Status: Running")) { running = true; continue; }
                        if (l.startsWith("Status: Stop")) { running = false; continue; }
                        if (running && l.startsWith("Momentary freq =")) {
                            String[] toks = l.substring("Momentary freq =".length()).trim().split("\\s+");
                            if (toks.length > 0) {
                                int v = safeInt(toks[0].replaceAll("[^0-9]", ""), 0);
                                if (v >= 8000 && v <= 768000) newSr = v;
                            }
                        } else if (running && l.startsWith("Format:")) {
                            String fv = l.substring("Format:".length()).trim();
                            newFmt = fv;
                            if (fv.contains("32")) newBits = 32;
                            else if (fv.contains("24")) newBits = 24;
                            else if (fv.contains("16")) newBits = 16;
                        }
                    }
                    if (newSr == 0) {
                        String hw = readText("/proc/asound/card" + c + "/pcm0p/sub0/hw_params");
                        if (hw != null && !hw.trim().equals("closed")) {
                            for (String raw : hw.split("\n")) {
                                String l = raw.trim();
                                if (l.startsWith("rate:")) {
                                    String[] toks = l.substring(5).trim().split("\\s+");
                                    if (toks.length > 0) newSr = safeInt(toks[0], 0);
                                } else if (l.startsWith("format:")) {
                                    newFmt = l.substring(7).trim();
                                    if (newFmt.contains("32")) newBits = 32;
                                    else if (newFmt.contains("24")) newBits = 24;
                                    else if (newFmt.contains("16")) newBits = 16;
                                }
                            }
                        }
                    }
                }
            }

            // 2) 3.5mm 有线耳机读取 MT6895/MT6368 活跃播放 PCM hw_params（跳过 closed）
            if (newSr == 0) {
                int[] pcms = {0, 1, 2, 3, 4, 5, 6, 7, 8, 9};
                for (int p : pcms) {
                    String hw = readText("/proc/asound/card0/pcm" + p + "p/sub0/hw_params");
                    if (hw == null || hw.trim().equals("closed")) continue;
                    int sr = 0;
                    int bits = 0;
                    String fmt = "";
                    for (String raw : hw.split("\n")) {
                        String l = raw.trim();
                        if (l.startsWith("rate:")) {
                            String[] toks = l.substring(5).trim().split("\\s+");
                            if (toks.length > 0) sr = safeInt(toks[0], 0);
                        } else if (l.startsWith("format:")) {
                            fmt = l.substring(7).trim();
                            if (fmt.contains("32")) bits = 32;
                            else if (fmt.contains("24")) bits = 24;
                            else if (fmt.contains("16")) bits = 16;
                        }
                    }
                    if (sr >= 8000) {
                        newSr = sr;
                        newBits = bits;
                        newFmt = fmt;
                        break;
                    }
                }
            }

            if (newSr != wiredSampleRate || newBits != wiredBits || !newFmt.equals(wiredFormat)) {
                wiredSampleRate = newSr;
                wiredBits = newBits;
                wiredFormat = newFmt;
                changed = true;
            }
            return changed;
        }

        int musicVolume() {
            if (!inited) init();
            if (audioManager == null || mGetStreamVolume == null) return 110;
            try {
                return ((Integer) mGetStreamVolume.invoke(audioManager, 3)).intValue(); // STREAM_MUSIC=3
            } catch (Throwable t) {
                return 110;
            }
        }

        int musicMaxVolume() {
            if (!inited) init();
            if (audioManager == null || mGetStreamMaxVolume == null) return 15;
            try {
                int m = ((Integer) mGetStreamMaxVolume.invoke(audioManager, 3)).intValue();
                return m > 0 ? m : 15;
            } catch (Throwable t) {
                return 15;
            }
        }

        void setMusicVolume(int idx) {
            if (!inited) init();
            if (audioManager == null || mSetStreamVolume == null) return;
            try {
                int maxV = musicMaxVolume();
                mSetStreamVolume.invoke(audioManager, 3, clampInt(idx, 0, maxV), 0);
            } catch (Throwable ignored) {}
        }

        int audioMode() {
            if (!inited) init();
            if (audioManager == null || mGetMode == null) return AUDIO_MODE_NORMAL;
            try {
                return ((Integer) mGetMode.invoke(audioManager)).intValue();
            } catch (Throwable t) {
                return AUDIO_MODE_NORMAL;
            }
        }

        int rotation() {
            if (!inited) init();
            if (displayObj == null || mGetRotation == null) return 0;
            try {
                return ((Integer) mGetRotation.invoke(displayObj)).intValue();
            } catch (Throwable t) {
                return 0;
            }
        }
    }

    static String routeName(int t) {
        switch (t) {
            case -1: return "unknown";
            case 0:  return "none";
            case 1:  return "earpiece";
            case 2:  return "speaker";
            case 3:  return "wired_headset";
            case 4:  return "wired_headphones";
            case 7:  return "bt_sco";
            case 8:  return "bt_a2dp";
            case 9:  return "hdmi";
            case 11: return "usb_device";
            case 12: return "usb_accessory";
            case 22: return "usb_headset";
            case 23: return "hearing_aid";
            case 24: return "speaker_safe";
            case 26: return "ble_headset";
            case 27: return "ble_speaker";
            default: return "type" + t;
        }
    }

    // -------------------------------------------------------------------------
    // xaga 双 NXP/Goodix TFA9874 (6-0034 / 6-0035) 只读遥测（100% 原厂，零写入）
    // -------------------------------------------------------------------------
    static final class PaController {
        static final float[] BOOST_DB = {0.0f, 1.50f, 2.25f, 3.00f};

        boolean pathsChecked = false;
        boolean hwAvailable = false; // 硬件功放超频/改写保持关闭，始终原厂
        boolean i2cPresent = false;
        String paChip = "TFA9874×2";
        String tfaProfile = "";
        boolean tfaAlgoEnabled = true;
        int calReL = 0, calReR = 0; // 原厂标定直流阻抗 Re0 (mΩ)，如 6322 / 7471
        int battMv = 4000;
        boolean watchdogTripped = false;
        int appliedTier = 0;
        String paStatus = "tfa9874_stock";
        long lastPollMs = 0;
        long lastTinymixMs = 0;

        void discoverHardware() {
            if (pathsChecked) return;
            pathsChecked = true;
            boolean d34 = new File("/sys/bus/i2c/devices/6-0034").exists();
            boolean d35 = new File("/sys/bus/i2c/devices/6-0035").exists();
            i2cPresent = d34 || d35;
            if (d34 && d35) paChip = "TFA9874×2";
            else if (i2cPresent) paChip = "TFA9874";
            else paChip = "原厂功放";
        }

        int readBatteryMv() {
            String s = readText("/sys/class/power_supply/battery/voltage_now");
            if (s == null) return battMv;
            try {
                long uv = Long.parseLong(s.trim());
                return (int) (uv > 100000 ? uv / 1000 : uv);
            } catch (Throwable t) {
                return battMv;
            }
        }

        static String parseActiveEnum(String rhs) {
            for (String tok : rhs.trim().split("\\s+")) {
                if (tok.startsWith(">") && tok.length() > 1) return tok.substring(1);
            }
            return "";
        }

        /** 只读查询 TFA9874 ALSA mixer 状态（不播放音频、不写任何寄存器/控制项）。 */
        void pollTfaTelemetry() {
            try {
                Process p = Runtime.getRuntime().exec(new String[]{
                        "/system/bin/sh", "-c",
                        "tinymix 'Left TFA Profile' 2>/dev/null; "
                                + "tinymix 'Left TFA Calibration' 2>/dev/null; "
                                + "tinymix 'Left TFA987X_ALGO_STATUS' 2>/dev/null"
                });
                BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream()));
                String ln;
                while ((ln = br.readLine()) != null) {
                    int colon = ln.indexOf(':');
                    if (colon < 0) continue;
                    String key = ln.substring(0, colon).trim();
                    String rhs = ln.substring(colon + 1).trim();
                    if (key.contains("TFA Profile")) {
                        String prof = parseActiveEnum(rhs);
                        if (!prof.isEmpty()) tfaProfile = prof;
                    } else if (key.contains("TFA Calibration")) {
                        int pIdx = rhs.indexOf('(');
                        String nums = (pIdx > 0 ? rhs.substring(0, pIdx) : rhs).trim();
                        String[] toks = nums.split("\\s+");
                        if (toks.length >= 2) {
                            try {
                                int v0 = Integer.parseInt(toks[0]);
                                int v1 = Integer.parseInt(toks[1]);
                                if (v0 > 0) calReL = v0;
                                if (v1 > 0) calReR = v1;
                            } catch (Throwable ignored) {}
                        }
                    } else if (key.contains("ALGO_STATUS")) {
                        String st = parseActiveEnum(rhs);
                        if (!st.isEmpty()) tfaAlgoEnabled = "ENABLED".equalsIgnoreCase(st);
                    }
                }
                p.waitFor();
            } catch (Throwable ignored) {}
        }

        void revertToStock(String reason) {
            // xaga 双 TFA9874 保持 100% 原厂，无需也绝不执行寄存器写入
        }

        /** 周期调用：仅只读遥测电池电压与 TFA9874 原厂状态，绝不写寄存器。 */
        void tick(int desiredTier, boolean speakerActive, boolean forcePoll) {
            long now = System.currentTimeMillis();
            if (!forcePoll && now - lastPollMs < 4000) return;
            lastPollMs = now;
            discoverHardware();
            battMv = readBatteryMv();
            if (forcePoll || lastTinymixMs == 0 || now - lastTinymixMs >= 30000) {
                lastTinymixMs = now;
                pollTfaTelemetry();
            }
            hwAvailable = false;
            appliedTier = 0;
            paStatus = i2cPresent ? "tfa9874_stock" : "stock";
        }
    }

    // -------------------------------------------------------------------------
    // 原子写出 status.json（供 WebUI 实时绘制频响曲线与状态遥测）
    // -------------------------------------------------------------------------
    static final float[] PLOT_FREQS = {
        20, 25, 32, 40, 50, 63, 80, 95, 110, 140, 165, 190, 230, 270, 330, 400, 480,
        600, 680, 850, 1120, 1450, 1950, 2550, 2950, 3180, 3800, 4200, 5200,
        6300, 7200, 8200, 9200, 11500, 14000, 15200, 17000, 20000
    };

    static float sampleNetDb(ComputedDsp d, boolean ch0, float freq) {
        if (d == null || d.bandCount == 0) return 0f;
        float[] pre = ch0 ? d.preCh0 : d.preCh1;
        float[] post = ch0 ? d.postCh0 : d.postCh1;
        int best = 0;
        float bestDist = Float.MAX_VALUE;
        for (int i = 0; i < d.bandCount; i++) {
            float dist = Math.abs(d.centers[i] - freq);
            if (dist < bestDist) { bestDist = dist; best = i; }
        }
        return pre[best] + post[best];
    }

    // -------------------------------------------------------------------------
    // 快速已安装桌面应用索引（仅扫描可启动应用 + 缓存至 apps_cache.json）
    // -------------------------------------------------------------------------
    static final class AppEntry {
        final String pkg;
        final String label;
        final boolean system;

        AppEntry(String pkg, String label, boolean system) {
            this.pkg = pkg;
            this.label = label;
            this.system = system;
        }
    }

    static int dumpLaunchableAppsJson(DeviceProbe probe, String outPath) {
        if (!probe.inited) probe.init();
        if (probe.pm == null) return -1;
        try {
            PackageManager pm = probe.pm;
            Intent intent = new Intent(Intent.ACTION_MAIN);
            intent.addCategory(Intent.CATEGORY_LAUNCHER);
            List<ResolveInfo> resolved = pm.queryIntentActivities(intent, 0);
            Map<String, AppEntry> dedup = new LinkedHashMap<>();
            if (resolved != null) {
                for (ResolveInfo ri : resolved) {
                    if (ri == null || ri.activityInfo == null) continue;
                    String pkg = ri.activityInfo.packageName;
                    if (pkg == null || pkg.isEmpty() || dedup.containsKey(pkg)) continue;
                    String label = "";
                    try {
                        CharSequence cs = ri.loadLabel(pm);
                        if (cs != null) label = cs.toString().replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').trim();
                    } catch (Throwable ignored) {}
                    if (label.isEmpty()) {
                        try {
                            ApplicationInfo ai = ri.activityInfo.applicationInfo;
                            if (ai != null) {
                                CharSequence cs = pm.getApplicationLabel(ai);
                                if (cs != null) label = cs.toString().replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').trim();
                            }
                        } catch (Throwable ignored) {}
                    }
                    if (label.isEmpty()) label = pkg;
                    ApplicationInfo ai = ri.activityInfo.applicationInfo;
                    boolean isSys = false;
                    if (ai != null) {
                        boolean sysFlag = (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
                        boolean updFlag = (ai.flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0;
                        isSys = sysFlag && !updFlag;
                    }
                    dedup.put(pkg, new AppEntry(pkg, label, isSys));
                }
            }
            List<AppEntry> list = new ArrayList<>(dedup.values());
            Collator coll = null;
            try { coll = Collator.getInstance(Locale.CHINA); } catch (Throwable ignored) {}
            final Collator finalColl = coll;
            list.sort((a, b) -> {
                if (a.system != b.system) return a.system ? 1 : -1;
                if (finalColl != null) {
                    int c = finalColl.compare(a.label, b.label);
                    if (c != 0) return c;
                }
                int c = a.label.compareToIgnoreCase(b.label);
                return c != 0 ? c : a.pkg.compareTo(b.pkg);
            });

            StringBuilder sb = new StringBuilder(Math.max(256, list.size() * 64));
            sb.append('[');
            for (int i = 0; i < list.size(); i++) {
                AppEntry e = list.get(i);
                if (i > 0) sb.append(',');
                sb.append("{\"p\":\"").append(jsonEscape(e.pkg))
                  .append("\",\"n\":\"").append(jsonEscape(e.label))
                  .append("\",\"s\":").append(e.system ? "true" : "false").append('}');
            }
            sb.append("]\n");

            File outFile = new File(outPath);
            File parent = outFile.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            File tmp = new File(outPath + ".tmp." + android.os.Process.myPid());
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(sb.toString().getBytes(StandardCharsets.UTF_8));
            }
            tmp.setReadable(true, false);
            if (!tmp.renameTo(outFile)) {
                Files.write(outFile.toPath(), sb.toString().getBytes(StandardCharsets.UTF_8));
                tmp.delete();
            }
            return list.size();
        } catch (Throwable t) {
            return -1;
        }
    }

    static boolean isCustomEmptyOrZero(EngineConfig cfg) {
        if (!isCustomPreset(cfg.preset)) return false;
        if (cfg.customFreq.length == 0) return true;
        boolean az = true;
        for (int i = 0; i < cfg.customGain.length; i++) {
            if (Math.abs(cfg.customGain[i]) > 0.01f
                    || (cfg.customIsPeq && (cfg.customType[i] == 3 || cfg.customType[i] == 4))) {
                az = false;
                break;
            }
        }
        return az && !cfg.asym && !cfg.mbcEnabled && cfg.hpfHz <= 0f
                && cfg.vbass <= 0 && cfg.width <= 0
                && Math.abs(cfg.balPort) < 0.05f && Math.abs(cfg.balLand) < 0.05f
                && Math.abs(cfg.bassTrim) < 0.01f
                && Math.abs(cfg.midTrim) < 0.01f
                && Math.abs(cfg.trebleTrim) < 0.01f;
    }

    // -------------------------------------------------------------------------
    // dax-default.xml 原厂基线与机型自检状态读取
    // -------------------------------------------------------------------------
    static final class BaselineInfo {
        String status = "unknown";
        String sdk = "";
        String sha256 = "";
        boolean daxEnhanced = false;
        boolean policyHiRes = false;
        String device = "";
        boolean isXaga = true;
        long lastMtime = -1L;
        boolean deviceProbed = false;

        private static boolean checkIsXaga(String dev) {
            if (dev == null) return false;
            String d = dev.trim().toLowerCase(Locale.US);
            return "xaga".equals(d) || "xagapro".equals(d) || "xagain".equals(d);
        }

        private void probeDeviceFallback() {
            if (deviceProbed) return;
            deviceProbed = true;
            try {
                Class<?> sp = Class.forName("android.os.SystemProperties");
                Method mGet = sp.getMethod("get", String.class, String.class);
                String d = (String) mGet.invoke(null, "ro.product.device", "");
                if (d == null || d.trim().isEmpty()) {
                    d = (String) mGet.invoke(null, "ro.product.vendor.device", "");
                }
                if (d != null && !d.trim().isEmpty()) {
                    device = d.trim().toLowerCase(Locale.US);
                    isXaga = checkIsXaga(device);
                }
            } catch (Throwable ignored) {}
        }

        void refresh() {
            File f = new File(BASELINE_CONF);
            if (!f.exists()) {
                status = "unknown";
                daxEnhanced = false;
                policyHiRes = false;
                probeDeviceFallback();
                return;
            }
            long mt = f.lastModified();
            if (mt == lastMtime) return;
            lastMtime = mt;
            String txt = readText(BASELINE_CONF);
            if (txt == null) return;
            boolean hasIsXaga = false;
            for (String raw : txt.split("\n")) {
                String line = raw.trim();
                int eq = line.indexOf('=');
                if (eq <= 0) continue;
                String k = line.substring(0, eq).trim();
                String v = line.substring(eq + 1).trim();
                switch (k) {
                    case "baseline_status":
                    case "status": status = v; break;
                    case "baseline_sdk":
                    case "sdk": sdk = v; break;
                    case "baseline_sha256":
                    case "sha256": sha256 = v; break;
                    case "dax_enhanced": daxEnhanced = "1".equals(v) || "true".equalsIgnoreCase(v); break;
                    case "policy_hires": policyHiRes = "1".equals(v) || "true".equalsIgnoreCase(v); break;
                    case "device_codename": device = v; break;
                    case "is_xaga": isXaga = "1".equals(v) || "true".equalsIgnoreCase(v); hasIsXaga = true; break;
                }
            }
            if (device.isEmpty()) {
                probeDeviceFallback();
            } else if (!hasIsXaga) {
                isXaga = checkIsXaga(device);
            }
        }
    }

    // -------------------------------------------------------------------------
    // 杜比全景声 DAX3 实时控制器（直连系统 com.dolby.dax.DolbyAudioEffect，支持外放/耳机双场景自动切换）
    // -------------------------------------------------------------------------
    static final class DolbyScene {
        boolean on;
        int profile;
        int ieq;
        boolean deOn;
        int deAmt;
        boolean vlOn;
        int vlAmt;
        boolean svOn;
        boolean hvOn;
        boolean beOn;
        boolean rrOn;
        int rrAmt;

        static DolbyScene defaultHeadphone() {
            // 蓝牙/有线耳机默认：零频响染色 + 透明杜比耳机空间虚拟环绕
            DolbyScene s = new DolbyScene();
            s.on = true;
            s.profile = 2; // Music
            s.ieq = 0;     // Off（零 EQ 染色）
            s.deOn = false; s.deAmt = 0;
            s.vlOn = false; s.vlAmt = 0;
            s.svOn = false;
            s.hvOn = true;  // 耳机空间虚拟环绕开
            s.beOn = false;
            s.rrOn = false; s.rrAmt = 0;
            return s;
        }

        String encode() {
            return (on ? "1" : "0") + "," + profile + "," + ieq + ","
                    + (deOn ? "1" : "0") + "," + deAmt + ","
                    + (vlOn ? "1" : "0") + "," + vlAmt + ","
                    + (svOn ? "1" : "0") + "," + (hvOn ? "1" : "0") + ","
                    + (beOn ? "1" : "0") + "," + (rrOn ? "1" : "0") + "," + rrAmt;
        }

        static DolbyScene decode(String line) {
            if (line == null || line.trim().isEmpty()) return null;
            String[] p = line.trim().split(",");
            if (p.length < 12) return null;
            try {
                DolbyScene s = new DolbyScene();
                s.on = "1".equals(p[0]);
                s.profile = Integer.parseInt(p[1]);
                s.ieq = clampInt(Integer.parseInt(p[2]), 0, 3);
                s.deOn = "1".equals(p[3]);
                s.deAmt = clampInt(Integer.parseInt(p[4]), 0, 10);
                s.vlOn = "1".equals(p[5]);
                s.vlAmt = clampInt(Integer.parseInt(p[6]), 0, 10);
                s.svOn = "1".equals(p[7]);
                s.hvOn = "1".equals(p[8]);
                s.beOn = "1".equals(p[9]);
                s.rrOn = "1".equals(p[10]);
                s.rrAmt = clampInt(Integer.parseInt(p[11]), 0, 10);
                return s;
            } catch (Throwable ignored) {
                return null;
            }
        }
    }

    static final class DolbyController {
        Object dax = null;
        boolean rawAudioEffectMode = false; // 第三方极简杜比移植包（无 DolbyAudioEffect Java 类）时走原生 AudioEffect 直连
        boolean available = false;
        boolean dsOn = false;
        int profile = 0;
        String profileName = "Dynamic";
        int ieqPreset = 0;
        boolean deEnabled = false;
        int deAmount = 0;
        boolean vlEnabled = false;
        int vlAmount = 0;
        boolean svEnabled = false;
        boolean hvEnabled = false;
        boolean beEnabled = false;
        boolean rrEnabled = false;
        int rrAmount = 0;
        String version = "";
        long lastPollMs = 0L;
        long lastInitTryMs = 0L;

        String activeScene = "speaker"; // speaker | headphone
        boolean sceneInitialized = false;
        DolbyScene speakerScene = null;
        DolbyScene headphoneScene = null;

        Method mGetDsOn, mSetDsOn, mGetProfile, mSetProfile, mGetProfileName;
        Method mGetIeq, mSetIeq, mGetDeEn, mSetDeEn, mGetDeAmt, mSetDeAmt;
        Method mGetVlEn, mSetVlEn, mGetVlAmt, mSetVlAmt;
        Method mGetSvEn, mSetSvEn, mGetHvEn, mSetHvEn, mGetBeEn, mSetBeEn;
        Method mGetRrEn, mSetRrEn, mGetRrAmt, mSetRrAmt;
        Method mGetDsVer, mResetProf, mRelease, mHasControl;

        void loadScenes() {
            String txt = readText(DOLBY_SCENES_CONF);
            if (txt == null) return;
            for (String raw : txt.split("\n")) {
                String line = raw.trim();
                int eq = line.indexOf('=');
                if (eq <= 0) continue;
                String k = line.substring(0, eq).trim();
                DolbyScene sc = DolbyScene.decode(line.substring(eq + 1));
                if (sc == null) continue;
                if ("speaker".equals(k)) speakerScene = sc;
                else if ("headphone".equals(k)) headphoneScene = sc;
            }
        }

        void saveScenes() {
            try {
                StringBuilder sb = new StringBuilder();
                if (speakerScene != null) sb.append("speaker=").append(speakerScene.encode()).append('\n');
                if (headphoneScene != null) sb.append("headphone=").append(headphoneScene.encode()).append('\n');
                File tmp = new File(DOLBY_SCENES_CONF + ".tmp");
                try (FileOutputStream fos = new FileOutputStream(tmp)) {
                    fos.write(sb.toString().getBytes(StandardCharsets.UTF_8));
                }
                tmp.setReadable(true, false);
                tmp.renameTo(new File(DOLBY_SCENES_CONF));
            } catch (Throwable ignored) {}
        }

        DolbyScene captureCurrent() {
            DolbyScene s = new DolbyScene();
            s.on = dsOn;
            s.profile = profile;
            s.ieq = ieqPreset;
            s.deOn = deEnabled; s.deAmt = deAmount;
            s.vlOn = vlEnabled; s.vlAmt = vlAmount;
            s.svOn = svEnabled; s.hvOn = hvEnabled;
            s.beOn = beEnabled;
            s.rrOn = rrEnabled; s.rrAmt = rrAmount;
            return s;
        }

        void saveCurrentToActiveScene() {
            if (!available) return;
            DolbyScene cur = captureCurrent();
            if ("headphone".equals(activeScene)) headphoneScene = cur;
            else speakerScene = cur;
            saveScenes();
        }

        boolean hasControl() {
            if (dax == null) return false;
            if (mHasControl == null) return true;
            try {
                return ((Boolean) mHasControl.invoke(dax)).booleanValue();
            } catch (Throwable t) {
                return false;
            }
        }

        void ensureControl() {
            ensureInit();
            if (dax == null) return;
            if (hasControl()) return;
            log("DolbyAudioEffect 控制权已被系统抢占，重建实例恢复控制");
            release();
            lastInitTryMs = 0L;
            ensureInit(0);
            if (dax != null && !hasControl()) {
                release();
                lastInitTryMs = 0L;
                ensureInit(10);
            }
        }

        boolean applyScene(DolbyScene s) {
            if (s == null) return false;
            for (int attempt = 0; attempt < 2; attempt++) {
                if (attempt == 0) {
                    ensureControl();
                } else {
                    release();
                    lastInitTryMs = 0L;
                    ensureInit(10);
                }
                if (dax == null) return false;
                try {
                    if (mSetDsOn != null) mSetDsOn.invoke(dax, s.on);
                    if (s.on && !rawAudioEffectMode) {
                        if (mSetProfile != null) mSetProfile.invoke(dax, s.profile);
                        if (mSetIeq != null) mSetIeq.invoke(dax, clampInt(s.ieq, 0, 3));
                        if (mSetDeEn != null) mSetDeEn.invoke(dax, s.deOn);
                        if (s.deOn && mSetDeAmt != null) mSetDeAmt.invoke(dax, clampInt(s.deAmt, 0, 10));
                        if (mSetVlEn != null) mSetVlEn.invoke(dax, s.vlOn);
                        if (s.vlOn && mSetVlAmt != null) mSetVlAmt.invoke(dax, clampInt(s.vlAmt, 0, 10));
                        if (mSetSvEn != null) mSetSvEn.invoke(dax, s.svOn);
                        if (mSetHvEn != null) mSetHvEn.invoke(dax, s.hvOn);
                        if (mSetBeEn != null) mSetBeEn.invoke(dax, s.beOn);
                        if (mSetRrEn != null) {
                            mSetRrEn.invoke(dax, s.rrOn);
                            if (s.rrOn && mSetRrAmt != null) mSetRrAmt.invoke(dax, clampInt(s.rrAmt, 0, 10));
                        }
                    }
                    poll(true);
                    return true;
                } catch (Throwable t) {
                    Throwable c = t.getCause() != null ? t.getCause() : t;
                    if (attempt == 0 && c instanceof UnsupportedOperationException) {
                        log("DOLBY_SCENE 写入受阻，自动重建实例重试: " + c.getMessage());
                        continue;
                    }
                    log("DOLBY_SCENE 应用失败: " + c.getClass().getSimpleName() + ": " + c.getMessage());
                    return false;
                }
            }
            return false;
        }

        String lastRouteName = "";
        long dolbyGuardDeadlineMs = 0L;

        boolean syncRouteScene(boolean isSpeaker, String rName, boolean sceneAuto) {
            String target = isSpeaker ? "speaker" : "headphone";
            if (!sceneInitialized) {
                loadScenes();
                activeScene = target;
                lastRouteName = rName;
                sceneInitialized = true;
                if (available) {
                    poll(true);
                    if ("speaker".equals(target) && speakerScene == null) {
                        speakerScene = captureCurrent();
                        saveScenes();
                    } else if ("headphone".equals(target) && headphoneScene == null) {
                        headphoneScene = captureCurrent();
                        saveScenes();
                    }
                }
                return false;
            }
            boolean routeSubChanged = !rName.equals(lastRouteName);
            lastRouteName = rName;
            if (target.equals(activeScene)) {
                // 同一耳机大类内切换具体形态（蓝牙 <-> 3.5mm <-> USB 小尾巴），或 HyperOS 插拔后延迟重置杜比时自动守护一次
                if (sceneAuto && available && "headphone".equals(target)) {
                    long now = System.currentTimeMillis();
                    if (routeSubChanged) {
                        dolbyGuardDeadlineMs = now + 1400L;
                    }
                    if (dolbyGuardDeadlineMs > 0L && now >= dolbyGuardDeadlineMs) {
                        dolbyGuardDeadlineMs = 0L;
                        poll(true);
                        DolbyScene want = (headphoneScene != null) ? headphoneScene : DolbyScene.defaultHeadphone();
                        if (want.on && (!dsOn || (want.hvOn && !hvEnabled) || profile != want.profile)) {
                            boolean ok = applyScene(want);
                            log("DOLBY_GUARD 有线/USB/蓝牙守护恢复 -> " + rName + " on=" + want.on
                                    + " prof=" + want.profile + " hv=" + want.hvOn + " ok=" + ok);
                            return ok;
                        }
                    }
                }
                return false;
            }
            if (!sceneAuto || !available) {
                activeScene = target;
                return false;
            }
            // 先把切换前当前场景的最新状态存盘（包含用户在系统设置里的手动修改）
            poll(true);
            saveCurrentToActiveScene();
            activeScene = target;
            DolbyScene next = "headphone".equals(target) ? headphoneScene : speakerScene;
            if (next == null && "headphone".equals(target)) {
                next = DolbyScene.defaultHeadphone();
                headphoneScene = next;
                saveScenes();
            }
            if ("headphone".equals(target)) {
                dolbyGuardDeadlineMs = System.currentTimeMillis() + 1400L;
            } else {
                dolbyGuardDeadlineMs = 0L;
            }
            if (next != null) {
                boolean ok = applyScene(next);
                log("DOLBY_SCENE 自动切换 -> " + target + " (" + rName + ") on=" + next.on
                        + " prof=" + next.profile + " ieq=" + next.ieq + " hv=" + next.hvOn
                        + " ok=" + ok);
                return ok;
            }
            return false;
        }

        private static Class<?> cachedDolbyClass = null;
        private static boolean dolbyClassScanned = false;

        /** 动态发现跨 ROM 杜比 Java 接口类（先查默认 BOOTCLASSPATH，再扫描第三方 ROM / 移植模块框架与 APK） */
        private static Class<?> findDolbyAudioEffectClass() {
            if (cachedDolbyClass != null) return cachedDolbyClass;
            try {
                cachedDolbyClass = Class.forName("com.dolby.dax.DolbyAudioEffect");
                return cachedDolbyClass;
            } catch (Throwable ignored) {}
            if (dolbyClassScanned) return null;
            dolbyClassScanned = true;

            List<String> candidates = new ArrayList<>();
            String[] fwDirs = {
                "/vendor/framework", "/system_ext/framework", "/product/framework",
                "/system/framework", "/odm/framework"
            };
            for (String d : fwDirs) {
                File dir = new File(d);
                File[] files = dir.listFiles();
                if (files == null) continue;
                for (File f : files) {
                    if (!f.isFile()) continue;
                    String n = f.getName().toLowerCase(Locale.US);
                    if ((n.contains("dolby") || n.contains("dax")) && (n.endsWith(".jar") || n.endsWith(".apk"))) {
                        candidates.add(f.getAbsolutePath());
                    }
                }
            }
            String[] appDirs = {
                "/system/priv-app", "/system_ext/priv-app", "/product/priv-app", "/vendor/priv-app",
                "/system/app", "/system_ext/app", "/product/app", "/vendor/app"
            };
            for (String d : appDirs) {
                File dir = new File(d);
                File[] sub = dir.listFiles();
                if (sub == null) continue;
                for (File s : sub) {
                    if (!s.isDirectory()) continue;
                    String n = s.getName().toLowerCase(Locale.US);
                    if (!n.contains("dolby") && !n.contains("dax")) continue;
                    File[] apks = s.listFiles();
                    if (apks == null) continue;
                    for (File a : apks) {
                        if (a.isFile() && a.getName().toLowerCase(Locale.US).endsWith(".apk")) {
                            candidates.add(a.getAbsolutePath());
                        }
                    }
                }
            }
            ClassLoader parent = DolbyController.class.getClassLoader();
            for (String path : candidates) {
                try {
                    dalvik.system.PathClassLoader cl = new dalvik.system.PathClassLoader(path, parent);
                    Class<?> cls = cl.loadClass("com.dolby.dax.DolbyAudioEffect");
                    cachedDolbyClass = cls;
                    log("DolbyAudioEffect 跨 ROM 动态加载成功: " + path);
                    return cls;
                } catch (Throwable ignored) {}
            }
            return null;
        }

        /** 底层兜底：通过 AudioEffect.queryEffects() 动态发现系统内任意 Dolby/DAP 音效节点（不写死厂商/ROM） */
        private AudioEffect.Descriptor findNativeDolbyDescriptor() {
            try {
                AudioEffect.Descriptor[] list = AudioEffect.queryEffects();
                if (list == null) return null;
                AudioEffect.Descriptor fallback = null;
                for (AudioEffect.Descriptor d : list) {
                    if (d == null) continue;
                    String type = d.type != null ? d.type.toString().toLowerCase(Locale.US) : "";
                    String uuid = d.uuid != null ? d.uuid.toString().toLowerCase(Locale.US) : "";
                    String name = d.name != null ? d.name.toLowerCase(Locale.US) : "";
                    String impl = d.implementor != null ? d.implementor.toLowerCase(Locale.US) : "";
                    if ("9d4921da-8225-4f29-aefa-39537a04bcaa".equals(uuid)
                            || "46d279d9-9be7-453d-9d7c-ef937f675587".equals(type)) {
                        return d;
                    }
                    if (fallback == null && (impl.contains("dolby") || name.contains("dolby")
                            || name.equals("dap") || name.contains("dax"))) {
                        fallback = d;
                    }
                }
                return fallback;
            } catch (Throwable ignored) {
                return null;
            }
        }

        void ensureInit() {
            ensureInit(0);
        }

        void ensureInit(int priority) {
            if (dax != null) return;
            long now = System.currentTimeMillis();
            if (now - lastInitTryMs < 5000L) return;
            lastInitTryMs = now;
            rawAudioEffectMode = false;
            mGetDsOn = mSetDsOn = mGetProfile = mSetProfile = mGetProfileName = null;
            mGetIeq = mSetIeq = mGetDeEn = mSetDeEn = mGetDeAmt = mSetDeAmt = null;
            mGetVlEn = mSetVlEn = mGetVlAmt = mSetVlAmt = null;
            mGetSvEn = mSetSvEn = mGetHvEn = mSetHvEn = mGetBeEn = mSetBeEn = null;
            mGetRrEn = mSetRrEn = mGetRrAmt = mSetRrAmt = null;
            mGetDsVer = mResetProf = mRelease = mHasControl = null;

            Class<?> cls = findDolbyAudioEffectClass();
            if (cls != null) {
                try {
                    Constructor<?> ctor = cls.getConstructor(int.class, int.class);
                    dax = ctor.newInstance(priority, 0);
                    mGetDsOn = cls.getMethod("getDsOn");
                    mSetDsOn = cls.getMethod("setDsOn", boolean.class);
                    try { mGetProfile = cls.getMethod("getProfile"); mSetProfile = cls.getMethod("setProfile", int.class); } catch (Throwable ignored) {}
                    try { mGetProfileName = cls.getMethod("getProfileName", int.class); } catch (Throwable ignored) {}
                    try { mGetIeq = cls.getMethod("getIeqPreset"); mSetIeq = cls.getMethod("setIeqPreset", int.class); } catch (Throwable ignored) {}
                    try { mGetDeEn = cls.getMethod("getDialogEnhancerEnabled"); mSetDeEn = cls.getMethod("setDialogEnhancerEnabled", boolean.class); } catch (Throwable ignored) {}
                    try { mGetDeAmt = cls.getMethod("getDialogEnhancerAmount"); mSetDeAmt = cls.getMethod("setDialogEnhancerAmount", int.class); } catch (Throwable ignored) {}
                    try { mGetVlEn = cls.getMethod("getVolumeLevelerEnabled"); mSetVlEn = cls.getMethod("setVolumeLevelerEnabled", boolean.class); } catch (Throwable ignored) {}
                    try { mGetVlAmt = cls.getMethod("getVolumeLevelerAmount"); mSetVlAmt = cls.getMethod("setVolumeLevelerAmount", int.class); } catch (Throwable ignored) {}
                    try { mGetSvEn = cls.getMethod("getSpeakerVirtualizerEnabled"); mSetSvEn = cls.getMethod("setSpeakerVirtualizerEnabled", boolean.class); } catch (Throwable ignored) {}
                    try { mGetHvEn = cls.getMethod("getHeadphoneVirtualizerEnabled"); mSetHvEn = cls.getMethod("setHeadphoneVirtualizerEnabled", boolean.class); } catch (Throwable ignored) {}
                    try { mGetBeEn = cls.getMethod("getBassEnhancerEnabled"); mSetBeEn = cls.getMethod("setBassEnhancerEnabled", boolean.class); } catch (Throwable ignored) {}
                    try {
                        mGetRrEn = cls.getMethod("getReverbReductionEnabled");
                        mSetRrEn = cls.getMethod("setReverbReductionEnabled", boolean.class);
                        mGetRrAmt = cls.getMethod("getReverbReductionAmount");
                        mSetRrAmt = cls.getMethod("setReverbReductionAmount", int.class);
                    } catch (Throwable ignored) {}
                    try { mGetDsVer = cls.getMethod("getDsVersion"); } catch (Throwable ignored) {}
                    try { mResetProf = cls.getMethod("resetProfileSpecificSettings", int.class); } catch (Throwable ignored) {}
                    try { mRelease = cls.getMethod("release"); } catch (Throwable ignored) {}
                    try { mHasControl = cls.getMethod("hasControl"); } catch (Throwable ignored) {}
                    available = true;
                    poll(true);
                    log("DolbyAudioEffect 已连接 (ver=" + version + ", on=" + dsOn + ", profile=" + profile + "/" + profileName + ", hv=" + hvEnabled + ")");
                    return;
                } catch (Throwable t) {
                    dax = null;
                    available = false;
                }
            }

            // 兜底：无 DolbyAudioEffect Java 类时（例如精简类原生第三方杜比移植模块），直接挂载底层 DAP AudioEffect
            AudioEffect.Descriptor desc = findNativeDolbyDescriptor();
            if (desc != null && desc.type != null && desc.uuid != null) {
                try {
                    Constructor<AudioEffect> aeCtor = AudioEffect.class.getDeclaredConstructor(
                            java.util.UUID.class, java.util.UUID.class, int.class, int.class);
                    aeCtor.setAccessible(true);
                    AudioEffect ae = aeCtor.newInstance(desc.type, desc.uuid, priority, 0);
                    dax = ae;
                    rawAudioEffectMode = true;
                    mGetDsOn = AudioEffect.class.getMethod("getEnabled");
                    mSetDsOn = AudioEffect.class.getMethod("setEnabled", boolean.class);
                    mHasControl = AudioEffect.class.getMethod("hasControl");
                    mRelease = AudioEffect.class.getMethod("release");
                    version = "DAP-Native (" + (desc.name != null ? desc.name : desc.uuid.toString()) + ")";
                    profileName = "DAP Native";
                    available = true;
                    poll(true);
                    log("Dolby 跨 ROM 底层直连成功: " + version + " uuid=" + desc.uuid + " on=" + dsOn);
                } catch (Throwable t) {
                    dax = null;
                    rawAudioEffectMode = false;
                    available = false;
                }
            }
        }

        void release() {
            if (dax != null && mRelease != null) {
                try { mRelease.invoke(dax); } catch (Throwable ignored) {}
            }
            dax = null;
            rawAudioEffectMode = false;
            available = false;
        }

        boolean poll(boolean force) {
            ensureInit();
            if (dax == null) return false;
            long now = System.currentTimeMillis();
            if (!force && now - lastPollMs < 2000L) return false;
            lastPollMs = now;
            try {
                boolean pOn = dsOn;
                int pProf = profile;
                boolean pHv = hvEnabled;
                if (mGetDsOn != null) dsOn = ((Boolean) mGetDsOn.invoke(dax)).booleanValue();
                if (!rawAudioEffectMode) {
                    if (mGetProfile != null) profile = ((Integer) mGetProfile.invoke(dax)).intValue();
                    if (mGetProfileName != null) {
                        try {
                            Object pn = mGetProfileName.invoke(dax, profile);
                            profileName = (pn != null) ? String.valueOf(pn) : ("Profile " + profile);
                        } catch (Throwable ignored) {}
                    }
                    if (mGetIeq != null) ieqPreset = ((Integer) mGetIeq.invoke(dax)).intValue();
                    if (mGetDeEn != null) deEnabled = ((Boolean) mGetDeEn.invoke(dax)).booleanValue();
                    if (mGetDeAmt != null) deAmount = ((Integer) mGetDeAmt.invoke(dax)).intValue();
                    if (mGetVlEn != null) vlEnabled = ((Boolean) mGetVlEn.invoke(dax)).booleanValue();
                    if (mGetVlAmt != null) vlAmount = ((Integer) mGetVlAmt.invoke(dax)).intValue();
                    if (mGetSvEn != null) svEnabled = ((Boolean) mGetSvEn.invoke(dax)).booleanValue();
                    if (mGetHvEn != null) hvEnabled = ((Boolean) mGetHvEn.invoke(dax)).booleanValue();
                    if (mGetBeEn != null) beEnabled = ((Boolean) mGetBeEn.invoke(dax)).booleanValue();
                    if (mGetRrEn != null) rrEnabled = ((Boolean) mGetRrEn.invoke(dax)).booleanValue();
                    if (mGetRrAmt != null) rrAmount = ((Integer) mGetRrAmt.invoke(dax)).intValue();
                    if (version.isEmpty() && mGetDsVer != null) {
                        Object v = mGetDsVer.invoke(dax);
                        if (v != null) version = String.valueOf(v);
                    }
                }
                available = true;
                return (pOn != dsOn || pProf != profile || pHv != hvEnabled);
            } catch (Throwable t) {
                release();
                return false;
            }
        }

        boolean processCommandFile() {
            File f = new File(DOLBY_CMD);
            if (!f.exists() || f.length() == 0) return false;
            String txt = readText(DOLBY_CMD);
            f.delete();
            if (txt == null || txt.trim().isEmpty()) return false;
            ensureControl();
            if (dax == null) return false;
            boolean changed = false;
            for (String raw : txt.split("\n")) {
                String line = raw.trim();
                int eq = line.indexOf('=');
                if (eq <= 0) continue;
                String k = line.substring(0, eq).trim().toLowerCase(Locale.US);
                String v = line.substring(eq + 1).trim();
                boolean bv = "1".equals(v) || "true".equalsIgnoreCase(v) || "on".equalsIgnoreCase(v);
                for (int attempt = 0; attempt < 2; attempt++) {
                    if (attempt == 1) {
                        release();
                        lastInitTryMs = 0L;
                        ensureInit(10);
                        if (dax == null) break;
                    }
                    try {
                        switch (k) {
                            case "on":
                                if (mSetDsOn != null) { mSetDsOn.invoke(dax, bv); changed = true; } break;
                            case "profile":
                                if (mSetProfile != null) { mSetProfile.invoke(dax, Integer.parseInt(v)); changed = true; } break;
                            case "ieq":
                                if (mSetIeq != null) { mSetIeq.invoke(dax, clampInt(Integer.parseInt(v), 0, 3)); changed = true; } break;
                            case "de_on":
                                if (mSetDeEn != null) { mSetDeEn.invoke(dax, bv); changed = true; } break;
                            case "de_amt":
                                if (mSetDeAmt != null) { mSetDeAmt.invoke(dax, clampInt(Integer.parseInt(v), 0, 10)); changed = true; } break;
                            case "vl_on":
                                if (mSetVlEn != null) { mSetVlEn.invoke(dax, bv); changed = true; } break;
                            case "vl_amt":
                                if (mSetVlAmt != null) { mSetVlAmt.invoke(dax, clampInt(Integer.parseInt(v), 0, 10)); changed = true; } break;
                            case "sv_on":
                                if (mSetSvEn != null) { mSetSvEn.invoke(dax, bv); changed = true; } break;
                            case "hv_on":
                                if (mSetHvEn != null) { mSetHvEn.invoke(dax, bv); changed = true; } break;
                            case "be_on":
                                if (mSetBeEn != null) { mSetBeEn.invoke(dax, bv); changed = true; } break;
                            case "rr_on":
                                if (mSetRrEn != null) { mSetRrEn.invoke(dax, bv); changed = true; } break;
                            case "rr_amt":
                                if (mSetRrAmt != null) { mSetRrAmt.invoke(dax, clampInt(Integer.parseInt(v), 0, 10)); changed = true; } break;
                            case "scene_preset": {
                                DolbyScene sp = DolbyScene.defaultHeadphone();
                                if ("hp_direct".equals(v)) {
                                    sp.on = false;
                                    sp.hvOn = false;
                                } else if ("hp_cinema".equals(v)) {
                                    sp.on = true; sp.profile = 1; sp.ieq = 0;
                                    sp.hvOn = true; sp.deOn = true; sp.deAmt = 4;
                                    sp.vlOn = true; sp.vlAmt = 3; sp.beOn = false;
                                } // hp_spatial = defaultHeadphone()
                                if (applyScene(sp)) changed = true;
                                break;
                            }
                            case "reset":
                                if (mResetProf != null) {
                                    int pid = v.isEmpty() ? profile : Integer.parseInt(v);
                                    mResetProf.invoke(dax, pid);
                                    changed = true;
                                }
                                break;
                        }
                        log("DOLBY_SET " + k + "=" + v);
                        break;
                    } catch (Throwable t) {
                        Throwable c = t.getCause() != null ? t.getCause() : t;
                        if (attempt == 0 && c instanceof UnsupportedOperationException) {
                            log("DOLBY_SET 写入受阻，自动重建实例重试 " + k + "=" + v);
                            continue;
                        }
                        log("DOLBY_SET 失败 " + k + "=" + v + ": " + c.getClass().getSimpleName() + ": " + c.getMessage());
                        break;
                    }
                }
            }
            if (changed) {
                poll(true);
                saveCurrentToActiveScene();
            }
            return changed;
        }
    }

    // -------------------------------------------------------------------------
    // 通知栏实时状态常驻显示（原生 cmd notification 异步更新，零阻塞）
    // -------------------------------------------------------------------------
    static final class StatusNotifier {
        static final String TAG = "xaga_spkeq_live";
        static final int SHELL_UID = 2000;
        static final int SHELL_NOTIF_ID = 2020;
        static final int SYS_NOTIF_ID = 2021;
        static final String SYS_CHANNEL_ID = "xaga_spkeq_status";
        static final String MOD_ID = "xaga_spk_eq";
        // 96x96 纯白透明单色杜比双 D 状态栏小图标（自适应深/浅色状态栏反色）
        static final String DOLBY_SMALL_B64 = ""
                + "iVBORw0KGgoAAAANSUhEUgAAAGAAAABgCAYAAADimHc4AAAGsklEQVR42u2cT6jUVRTHP+f3m2dhphhC"
                + "EuEiwQiebQQRxBCEkloGubAWRWqbosAQpGzKEAQhqU0q5KKELFoWFgQPRBLBRSVSgi2khcEjeWaSvpnf"
                + "aTHnNtfhzW/+z/x+dr4wvMf87r1z7vmee+6593fvAYfD4XA4HA6Hw+FwOBwOh8PhcDgcDsdIIXkPVTUB"
                + "kh7aU/ubiYjeTYpSVTF9SSe9tSATkawvAgYUOJCnZSTEFJ6YjnKVOPQRoKqJiGSquhnYDGQ5I0GtnWvA"
                + "T8AN4JKIzLW0mQI6qo4MW/EiUm/5fhnwELASeBxYHvV9Qcs3nc2IyEzQaWuhSpvKiTXwNPBmH/2YVdUf"
                + "gdPAd8C50KGiEmEjVkzOusm5HngSeCJSetpj04uBmUinXREQcAOo2afSxY+FIbsC2GKfKnBRVb8EPheR"
                + "XyIiJu6aWi1eVR8GXgaeAx5rY9ndGE/Q2Y1+hKrY36o2MK+9IVPVmtXLou//UdVPVHW6xTVN0urD/9Mm"
                + "21xLP+atL1lLXzoh6Kwa63Qhix3V3JKaBYhZTB24B3gROK+qH6rqMhGptxNuxMqv2Dy3TFX3A+dNtqUm"
                + "a2ayV6wvvUY/XSEZU38T64Ra5xYBrwLnVPUpEampamLuYOQuxybEmqpuBM4Bb5lMdZMxHZdukjEbnkRE"
                + "1IA1wClVfUdEMhHR2C2MKjQ2y3/dJsc1JotGlj42jJuAmIhK5Jqqqno0cgsyCss3kuuqehT4wBSeRa5y"
                + "7JgUAfHvJ8A8sAOYUdUHABnmSAghpqouV9WT9lu1Iuhg0gSE0TBlCtkIfG3uQIcxEsIWgq07jll4OT9J"
                + "qy8aAfGapAZsAI7Y+mAY8qWR23nWlD9VlE4XiYBAwjywQ1Wrg4aoNqfUbMINbmeqSB0uGgHxSNinqltM"
                + "gWkfyg+h5gbgkLWZFq2zRSQg3oU8oqpLe50PQlmreyKK68UJ6F6uGrAa2GMTaC+yhp3HPcAj1lZS1I4W"
                + "FamtEXar6qNA1k1oaq6nbnV2WxspBba0oiK4i0XAXouKpId6e60uRXQ9ZSAgyKfANlVdbZaddFjt1lX1"
                + "QQs5teh9LDoBQnMX9YUuZA7PXgHuo7mj6QQMQcbtqhp2LNshszLPF931lI2AzKKZdbZjmi7gflKbJ9ZZ"
                + "2awM/SsDAUTK3Jpj2eG7rbR5/+oEDB4RbbJJOGvjfhJgU1ncT5kICHJOA4tb3xmEvX4aJxCmy9S3Mo0A"
                + "Be4HVi1g4eH/VVZGfQQMHwrcS+NgVDsCVlqZ0pzCKxsBAGtzCFjbUtYJGAEBK3LKrHACRo9an8+cAMfd"
                + "QUClz2dOwJAWY7M5ZWbLtAgrKwE/LzDRasszJ2BEBPwDXM0h4KqVcQJGEIIK8BdwJYeAK1ZGyhKKlmk3"
                + "FOACcNPe+/6n4OhQ700rE9dxAoa4CDudc0IinIQ4XabFWJl2QzPgVI5yw3enKMnLmLIQEJT5G42bNdJ6"
                + "g9HcUN22qM9b2VK8lCkLAQAnROQ2+Wd8EivzWVncUNEJCLdWbgGfdjG5hmcfA3/TPNbiBAxg/QKcFJHL"
                + "9uK9/bV/e2EvIn8AX9G8IOgEDBD53AYOmH/XHuodsLqFdkVFJiCc6TwkIr9GYWb+crnxvji1OodonjF1"
                + "Anp0PRXgMnAw5yRE2/pW56BFRJWiuqIiEqCmLAV2icj1hmF3n9IglLW622levFYnoDNCjoX3ROR7u2bU"
                + "swsxV1QRkbM0jqlXiuiKkgIqfwo4JiJV8+V9v2a0K0oVETlM44ZkuIPmBORY/llgl0U9w/DbdSNyp4Wm"
                + "U0UioQgEKM17u2eAZyx+l2GksrE2wm7pDuALmveS9f9OQMi9M2UuYrOI/MmQEzpZWyoi10RkW+SOYMLR"
                + "UTJBqw8X51KgKiI7Q9aUUSRxCu8MInf0hk3KySRHQzIBxddpJuu4BGwVkXdDuppRpjKztjMj+TCNfHiX"
                + "aKYtqI+biGSMriYoPrUtgo+A9SLybciSMo70ZSKiUYh6hkZeuPdNpjQiIiszAcHSw9AOruYWcJzGTZfX"
                + "RGRu0FBzwBA1EZE5EXmbxs2a48B1mhe7g6sMI2PoBlLpwnJD0r5uCZXI0gMuAu2S9k1scRTdM0hE5ALw"
                + "kqru486kfZU2gUM3YXXHSb4TAUusTK8nzmaBTmkrC7EqNbdXj9JW/k4jgdR+2qetTHow7iX9EBBY+4bG"
                + "SYNhJm4t5M5kmPxb0lj+YJ+BErfmjQRPXdxe/smlLl5Aib1MvuDJu+8YCUVP1+xwOBwOh8PhcDgcDofD"
                + "4XA4HA6Hw3FX41+PorJvczJf3wAAAABJRU5ErkJggg==";
        static final String DOLBY_ICON_SPEC = "data:base64," + DOLBY_SMALL_B64;
        // 96x96 深蓝圆角杜比双 D 徽章（用于 HyperOS miui.appIcon 替换通知卡片左侧安卓机器人图标）
        static final String DOLBY_CARD_B64 = ""
                + "iVBORw0KGgoAAAANSUhEUgAAAGAAAABgCAYAAADimHc4AAANzklEQVR42u1de5BU1Zn/fd+53T09z57u"
                + "AXnMaoI4PDdYqJukjM5CUEOomE1SsMuaQBHJLrpsNoUpLVNxhTJVKd1gpbJGQq3GAmPGOKXJmkKMmkRd"
                + "EzURSgwKDANIRHRguufVQ09P33O+/ePebnuYmZ5XN3QP96uaonqmu7nn9/vO73uce+4BJm4EQAGNlvMv"
                + "CJPb3LGuzMtYJ/IFDDQy8JJ99h9qLlkUAjonGe4hdB3f1wNADyYEGOL3BSOA3c9pAJg+fXp5H1VfTgZL"
                + "RWQxAX8Dwuw8EFxMJgAgIh8C9B4T/gxDr6f86pXuE+/EssbKYyWCxj79nP+g9qJZCwn+tSCzCkQXEzEg"
                + "AvdCJ6X2ELmQEQEiEDFRED0D0KOxDw4+n+WgkiYtXwSk3ye1F81aCLI2EXATsfKLGBdx0e7VpS9iMpoL"
                + "rAhADBATu44n8rwQ/ddZRJh8EJDl9ZdtJqI7iZVfjAYgNkAXQuDNQYgYgIiI2Z39j6eYNvacPBh1gvXg"
                + "GDkWAhQAXTVjRsRnKh8jVjd4wA9rGgARKxZjDkPMV2Nth/80EglqJPAj0xquYgk8Q6z+ToxtOwLogT9s"
                + "ciLGJuIpIP6nYEWkLdG7Zw8Aazg5Ujm+zESmzbpSoJ4jopki2gbI8oAfUdXZjYdlxPTFsvLak329sTdc"
                + "rGU0EkQAUDVjbthn5M9E9PEs8D0bvZl07iTGvrrj1JFXs+NptqcP5f2wjHmciD3wJyZJ7pywfjV16scv"
                + "csHnXAQoADo8reE/mdUyEdsDf8IkiCGiqSn2/SyriB0yBjAAicyYMwdCTRBDjp55mj9xEozNbM0OVtQe"
                + "TcRjb2bHAz5L+8Vo+Q4x+5z81gM/X4FZxIgIvoP58/1ufBhQsbIjPZfNI6J/FKONm2p6lq9ZIMawsuaE"
                + "o6l/dr2fswhodKs4fIOYA573F2QWACIiwL9lSxClpQf19cHaVPlhIprpEsAeaPlvXRBIiOyr2j84shcA"
                + "cxroWl2+mImmeeAXFH8NZtZGXZdWHgauYAAgoSVgVi4BnhVGhshppJplzuuXhIE97mKDudzp55On/QVk"
                + "wFkr4bn19fVBAMbpWTc2WiDMytGe8CxvkRhCQKTXBOoACAMwNceOVQGY7a5keQQUOBUi4iBrddlHaSiR"
                + "EMjT/nPLhYGX7Zx/y1ujjUYRu0tlsf5cjiVvBKRSNnLdCMDM8FlWZnBGBMYUh+oxM9i9LhFByrZHuDaC"
                + "ZaniIYCIEA6HcnpOf7Ifp6NR2LazHlEWCKC8vAxMDFvr8zP9lYIRgzNnEuhLJp3fWQpTIhH4A/6c3t/T"
                + "E8/LLLAmCnwqlUI4XIuXX/hfVFdXQUQGEJF+3RPvReuRozh4sBX7/vI29uzdh7ffOYS+ZBI11VXw+awM"
                + "OQUH3lJIpWy0xzpQFghgwfw5uGLxIiz62wWYO3c2Zl86C1WVFcOOpbu7B9cu+yJisQ74fL4JEZHXGVBR"
                + "UTHse2pqqlE/czr+/tqrAQC2bePl/3sVTU/8Er96ejfa22MIhWqglIIu0IxIf3d7ewzhcC2+vnY1Vq/6"
                + "Eq695tOwLGtMBFKe6tW8xgARGeQ1Ge8BIMY4lTgBlmVh6ZJrsHTJNdj0Hxvw3w8+jMef+CW6u3tQU1OV"
                + "99lgWQpdXT0oLw/iX7+xFv9+682YN7ch83etdebaiHnIYig9Nife5Sn+5DNzyPXDRFBKwbIUlFIQAbQ2"
                + "0Fpj3twGPPije/HcM8341CevQDTWCaU4L15GRFCKEY114lOfvALPPdOMB390L+bNbYDWGlo7TpF9bTzC"
                + "WCiP3ZrzVgcQAUoxlFIwxsDWGlcuXoTfPvsUNt5yM6KxzlGnhCOlk9FYJzbecjN+++xTuHLxIthawxgD"
                + "pZRL9HnMwIolDbSUgtYGRMAPf3APHvrJ/eiJx2GGkbTRgG9E0BOP46Gf3I8f/uAeEDmzzlIKzMVRgxZV"
                + "JZyWHa011q1ZjYe23Y9EIjFuAhKJBB7adj/WrVkNrXVGjorJiq4VQW6sSKVS+NpNq7DlrtvRfrp9jFmK"
                + "hfbT7dhy1+342k2rkEqloJTKq3ZPWgKyQUylbNx+20asXbMa7dHYqEiwLAvt0RjWrlmN22/biFTKHhN5"
                + "HgFnZS8igq33bsasj12MRF9fTi8mIiT6+jDrYxdj672bISJ5y6YuOALSwVlrjUgkjO9tuRPxeDynhivF"
                + "iMfj+N6WOxGJhKG1LppgW5IEpCVFa42VX7kRK5Zfh86ubiilhqxyO7u6sWL5dVj5lRuhtS5q6SkZAtIV"
                + "KDNj3ZrVsO3hq1DbtrFuzWowc8m0vkuCAKdyFqxYvgyLL/8Eent7B0gLM6O3txeLL/8EVixf5mq/8gjI"
                + "Z0DWWiMQCOALK25Aoi85iIBEXxJfWHEDAoFAJuf3CMgzCQCwdMln4Pf7BiyYGGPg9/uwdMlnJty+8AjI"
                + "kREBwIJ5c1A/cwb6+/szjbH+/n7Uz5yBBfPmDHivR0CeZ4AxBrW1ITTMvhR9SUeGmBl9ySQaZl+K2toQ"
                + "jDHeDChkNgQAU6dEBknQ1CmRAe/xCCggAQsXzoNt64wE2bbGwoXzPALOlQ21ZKnP08L+BUnAZLKSJGC4"
                + "VkQpWkltQU1nN/v3H4BlqYzeW5bC/v0HSq4GKLkZkAb31OnooEr41OmoR0ChMyBmRkdHJ1paj6AsEIAx"
                + "BsYYlAUCaGk9go6OzpJqxJUUAem8/+0Dh3Di/ZPw+/2Z+5D8fj9OvH8Sbx84NOC9HgEFqAF+9/tX0N+f"
                + "GiRB/f0p/O73r5RcLVAy6wFKKSSTSfx6128QLAsMqoSDZQH8etdvkEwmM+1rj4A8Fl5EhF27X8DeN99C"
                + "RUXFIAIqKiqw9823sGv3C5n2tUdAHrMfYwwe2dmUc5nRsiw8srOppBpyRU+AbdtQSqH5yaexa/fzCNVU"
                + "D9uKCNVUY9fu59H85NNQSuVcvvQIGGXmo5RCNBrDd+/+PiorK6G1ySFVBpWVlfju3d9HNBrL3HfqETDO"
                + "wOvcK0q47Y7NOPruXxEsK8sZXEUEwbIyHH33r7jtjs1uLDBFHZC5mKXH57Nw39YHsGNnE+oi4VFJim3b"
                + "qIuEsWNnE+7b+oC788b2CBib52v4fD48+tgTuPue+1A3pW5MINq2jbopdbj7nvvw6GNPwOfzuRswxCMg"
                + "d7ppMjn/IzubsP6WTQgGg+MCTkQQDAax/pZNeGRnU6Y2yBVDLlgC0hs0nHtBgW99+y6s37AJVZWVYKJx"
                + "E8BEqKqsxPoNm/Ctb9/l7oThzAaNC5qA7C1K6Q0ab+zdh89+7st4YNvDiIRDE24rpD8bCYfwwLaH8dnP"
                + "fRlv7N2X2aCRvUWp5AlIN8aG+zGuttu2divbj7YoHTjYglu/eQeu//xKvPb6HkTCobxlL2nZiYRDeO31"
                + "Pbj+8ytx6zfvwIGDLQO2KGVfmxlhLPmMJXlbkPH5rJwb2AgAslatzt6mGot1IBSqQXV1VUH2C9u2RnV1"
                + "FbTW2P4/O9D85NP4hxuXj2mbanpsPp9VXASICGKxTti2HvdG7bq6cMYDC9lTAoC6ujBSKRs/3dGEnz/+"
                + "1Lg2audrFhAA1FxySUglA+8CVOMegzGmRgoRoaqqsoQfVdB3Lh9VYIiYYWRJtO3Qi3mdASM9rKOmqmrQ"
                + "wzoMzl/XMk18eXkQlRXlmbH0njmDnng8p98W1cM6RquLukj7Mo4jfGROcFajyrCKhoDJdHDPuRxLdho6"
                + "OY8+KlIjoqyHd4uQlNg9QqVuxpAvTQCFiBKAvE/eTDgnzi8iSVL6RJoAPn78eJ8IHXGfWuERUMDw4jw9"
                + "1/RYU7recwlwHl3MJH9xCBCPgAIqDxEBhJa2t9oSABQDewwAkOE/OuGfvDumC5hfgUgg9CoAAzRS5rg9"
                + "O9j3shjT5RLgzYLCyD9DhAi0y3n9krhgr1Rdx493gfCscyKfaA+s/MsPQGTEHLXQ+Sc47R7jyk0zAAgJ"
                + "bXdbQZ4MFUB+iJkI2NnW1tYL9xSNNNAaAEfbDr1oRL9IxJnzgj3LV/bDJNq09xN+jKzzmM8+RQksvAXe"
                + "E9Tzjb8mZhaYH8c/aGnHR2cODzhHTACoRG/0WLCydgGxtRBibE+O8pF6MouYY6jQ6/o6OlLZSQ4PDhRg"
                + "2/JtEGOOEalhTwH1bLTSA4FAYMxNHUePduGsbgMP8QF0n3gnRsAqETnjqpFHwvjA10RKGZhbY6daX3MV"
                + "ZwCWapgPWol49ESwMvw+EX8pfaa9FxvGCD4rS4ze3tF2eAucZuegxGY4fbeBRiv24eEdRut/AUgTZc7J"
                + "9WzEfB8gVpZovT3W1rLBOVV76KxyJI+2ANi10xuuJkEzEU93j7dleJu8h/B60URsicAWmI0dHx7eniU7"
                + "Mh4C0jKlI5E5M8QnPyVWN0AEIlq7R16x5/FiALaIGWJMi5B8veODlj9giAOchwJ3NHqmEolodyIe/Vmw"
                + "PPIegEuJ1TQCkdM9FQ2QjJHYUtX2LNAJRMTEiiHSJka2oj91c8fp1sOjAX+sQFHmIubP94ej+qsgrAfh"
                + "0054cLItt5s9WbMmdkFH2vdE5KAIfuET37ZTp/a3ZcVWMxZQx2ArFdCcYTYyreEqA2oE5HoSzAVQR8zB"
                + "ydnNMQKRGIjfgcjrpPBstNy8gtZW56YiNFrASxpj6CaPVyoIWMlA84DgUl9fHzwjtRGy+2dPLuhtJx9h"
                + "+VCS5mQs1to9hFManKc2vnLTrAvpAGjOGvOE4t3/A4rUu4mj3IhIAAAAAElFTkSuQmCC";
        String lastKey = "";
        String lastTitle = "";
        String lastBody = "";
        boolean posted = false;
        boolean channelSilenced = false;
        long lastAliveCheckMs = 0L;
        volatile boolean checkingAlive = false;

        private Object getNotificationManager() {
            try {
                Class<?> sm = Class.forName("android.os.ServiceManager");
                Object binder = sm.getMethod("getService", String.class).invoke(null, "notification");
                if (binder == null) return null;
                Class<?> stub = Class.forName("android.app.INotificationManager$Stub");
                return stub.getMethod("asInterface", Class.forName("android.os.IBinder")).invoke(null, binder);
            } catch (Throwable ignored) {
                return null;
            }
        }

        private void ensureSilentChannel() {
            if (channelSilenced) return;
            try {
                Object nm = getNotificationManager();
                if (nm == null) return;
                Method mGet = nm.getClass().getMethod("getNotificationChannelForPackage",
                        String.class, int.class, String.class, String.class, boolean.class);
                Object ch = mGet.invoke(nm, "com.android.shell", SHELL_UID, "shell_cmd", null, true);
                if (ch != null) {
                    ch.getClass().getMethod("setImportance", int.class).invoke(ch, 2); // IMPORTANCE_LOW (静音无弹窗)
                    ch.getClass().getMethod("setSound", android.net.Uri.class, android.media.AudioAttributes.class)
                            .invoke(ch, null, null);
                    ch.getClass().getMethod("enableVibration", boolean.class).invoke(ch, false);
                    ch.getClass().getMethod("enableLights", boolean.class).invoke(ch, false);
                    Method mUpd = nm.getClass().getMethod("updateNotificationChannelForPackage",
                            String.class, int.class, Class.forName("android.app.NotificationChannel"));
                    mUpd.invoke(nm, "com.android.shell", SHELL_UID, ch);
                    channelSilenced = true;
                }
            } catch (Throwable ignored) {}
        }

        private static String shQuote(String s) {
            return "'" + (s == null ? "" : s.replace("'", "'\\''")) + "'";
        }

        private static String resolveWebUiTarget(String modId) {
            String[] ksuPkgs = {
                "me.weishu.kernelsu",
                "com.rifsxd.ksunext",
                "com.sukisu.ultra"
            };
            String[] roots = {"/data/user/0/", "/data/data/"};
            for (String pkg : ksuPkgs) {
                for (String root : roots) {
                    String xml = readText(root + pkg + "/shared_prefs/settings.xml");
                    if (xml == null || xml.isEmpty()) continue;
                    int idx = xml.indexOf("name=\"intent_token\"");
                    if (idx < 0) continue;
                    int gt = xml.indexOf('>', idx);
                    int lt = gt > 0 ? xml.indexOf('<', gt + 1) : -1;
                    if (gt > 0 && lt > gt + 1) {
                        String tok = xml.substring(gt + 1, lt).trim();
                        if (!tok.isEmpty()) {
                            return pkg + "|ksu://webui?id=" + modId + "&token=" + tok;
                        }
                    }
                }
            }
            return "";
        }

        private static android.app.PendingIntent buildWebUiPendingIntent(String modId, String webuiTarget) {
            try {
                try { android.os.Looper.prepare(); } catch (Throwable ignored) {}
                Class<?> atCls = Class.forName("android.app.ActivityThread");
                Object at = atCls.getMethod("systemMain").invoke(null);
                android.content.Context ctx =
                        (android.content.Context) atCls.getMethod("getSystemContext").invoke(at);
                if (ctx == null) return null;
                PackageManager pm = ctx.getPackageManager();
                Intent intent = null;
                if (webuiTarget != null && !webuiTarget.isEmpty()) {
                    int sep = webuiTarget.indexOf('|');
                    if (sep > 0 && sep + 1 < webuiTarget.length()) {
                        String pkg = webuiTarget.substring(0, sep);
                        String uri = webuiTarget.substring(sep + 1);
                        Intent cand = new Intent(Intent.ACTION_VIEW, android.net.Uri.parse(uri));
                        cand.setPackage(pkg);
                        cand.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                        if (pm == null || pm.resolveActivity(cand, 0) != null) {
                            intent = cand;
                        }
                    }
                }
                if (intent == null) {
                    Intent cand = new Intent(Intent.ACTION_VIEW, android.net.Uri.parse("ksu://webui/" + modId));
                    cand.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                    if (pm != null && pm.resolveActivity(cand, 0) != null) {
                        intent = cand;
                    }
                }
                if (intent == null) {
                    String[][] fallbacks = {
                        {"io.github.a13e300.ksuwebui", "io.github.a13e300.ksuwebui.WebUIActivity"},
                        {"com.dergoogler.mmrl.wx", "com.dergoogler.mmrl.wx.ui.activity.webui.WebUIActivity"},
                        {"me.bmax.apatch", "me.bmax.apatch.ui.WebUIActivity"},
                        {"me.weishu.kernelsu", "me.weishu.kernelsu.ui.webui.WebUIActivity"},
                    };
                    for (String[] fb : fallbacks) {
                        Intent cand = new Intent();
                        cand.setClassName(fb[0], fb[1]);
                        cand.putExtra("id", modId);
                        cand.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                        if (pm != null && pm.resolveActivity(cand, 0) != null) {
                            intent = cand;
                            break;
                        }
                    }
                }
                if (intent == null) return null;
                int flags = android.app.PendingIntent.FLAG_UPDATE_CURRENT | android.app.PendingIntent.FLAG_IMMUTABLE;
                return android.app.PendingIntent.getActivity(ctx, SYS_NOTIF_ID, intent, flags);
            } catch (Throwable ignored) {
                return null;
            }
        }

        static boolean postNativeAsSystem(String title, String body, String webuiTarget) {
            try {
                Class<?> sm = Class.forName("android.os.ServiceManager");
                Object binder = sm.getMethod("getService", String.class).invoke(null, "notification");
                if (binder == null) return false;
                Class<?> stub = Class.forName("android.app.INotificationManager$Stub");
                Object nm = stub.getMethod("asInterface", Class.forName("android.os.IBinder")).invoke(null, binder);
                if (nm == null) return false;

                // 1) 创建/静音独立通知通道（IMPORTANCE_LOW=2，无声无震动无弹窗）
                android.app.NotificationChannel ch = new android.app.NotificationChannel(
                        SYS_CHANNEL_ID, "xaga 杜比音效状态", 2);
                ch.setSound(null, null);
                ch.enableVibration(false);
                ch.enableLights(false);
                Class<?> plsCls = Class.forName("android.content.pm.ParceledListSlice");
                Object slice = plsCls.getConstructor(List.class).newInstance(Collections.singletonList(ch));
                nm.getClass().getMethod("createNotificationChannels", String.class, plsCls)
                        .invoke(nm, "android", slice);

                // 2) 构造通知对象：状态栏小图标用纯白双D，HyperOS 卡片左侧图标用 miui.appIcon 替换安卓机器人
                byte[] smallBytes = android.util.Base64.decode(DOLBY_SMALL_B64, android.util.Base64.DEFAULT);
                byte[] cardBytes = android.util.Base64.decode(DOLBY_CARD_B64, android.util.Base64.DEFAULT);
                android.graphics.drawable.Icon smallIcon =
                        android.graphics.drawable.Icon.createWithData(smallBytes, 0, smallBytes.length);
                android.graphics.drawable.Icon cardIcon =
                        android.graphics.drawable.Icon.createWithData(cardBytes, 0, cardBytes.length);

                android.app.Notification n = new android.app.Notification();
                n.when = System.currentTimeMillis();
                n.visibility = android.app.Notification.VISIBILITY_PUBLIC;
                n.flags = android.app.Notification.FLAG_ONGOING_EVENT
                        | android.app.Notification.FLAG_NO_CLEAR
                        | android.app.Notification.FLAG_ONLY_ALERT_ONCE;
                java.lang.reflect.Field fIcon = android.app.Notification.class.getDeclaredField("mSmallIcon");
                fIcon.setAccessible(true);
                fIcon.set(n, smallIcon);
                java.lang.reflect.Field fCh = android.app.Notification.class.getDeclaredField("mChannelId");
                fCh.setAccessible(true);
                fCh.set(n, SYS_CHANNEL_ID);
                if (n.extras == null) n.extras = new android.os.Bundle();
                n.extras.putString("android.title", title);
                n.extras.putString("android.text", body);
                n.extras.putString("android.substName", "xaga 杜比音效");
                n.extras.putParcelable("miui.appIcon", cardIcon);
                android.app.PendingIntent pi = buildWebUiPendingIntent(MOD_ID, webuiTarget);
                if (pi != null) n.contentIntent = pi;

                nm.getClass().getMethod("enqueueNotificationWithTag",
                        String.class, String.class, String.class, int.class,
                        android.app.Notification.class, int.class)
                        .invoke(nm, "android", "android", TAG, SYS_NOTIF_ID, n, 0);
                return true;
            } catch (Throwable t) {
                Throwable c = t.getCause() != null ? t.getCause() : t;
                System.err.println("postNativeAsSystem err: " + c.getClass().getSimpleName() + ": " + c.getMessage());
                return false;
            }
        }

        static final String NOTIF_DEX_TMP = "/dev/spkeq_notif.dex";
        boolean dexStaged = false;

        private void ensureNotifDex() {
            if (dexStaged && new File(NOTIF_DEX_TMP).exists()) return;
            try {
                String cp = System.getenv("CLASSPATH");
                if (cp == null || cp.isEmpty()) cp = "/data/adb/modules/xaga_spk_eq/spk-eq.dex";
                File src = new File(cp);
                File dst = new File(NOTIF_DEX_TMP);
                if (src.exists()) {
                    try (FileInputStream fis = new FileInputStream(src);
                         FileOutputStream fos = new FileOutputStream(dst)) {
                        byte[] buf = new byte[16384];
                        int n;
                        while ((n = fis.read(buf)) > 0) fos.write(buf, 0, n);
                    }
                    dst.setReadable(true, false);
                    dexStaged = true;
                }
            } catch (Throwable ignored) {}
        }

        static boolean cancelNativeAsSystem() {
            try {
                Class<?> sm = Class.forName("android.os.ServiceManager");
                Object binder = sm.getMethod("getService", String.class).invoke(null, "notification");
                if (binder == null) return false;
                Class<?> stub = Class.forName("android.app.INotificationManager$Stub");
                Object nm = stub.getMethod("asInterface", Class.forName("android.os.IBinder")).invoke(null, binder);
                if (nm == null) return false;
                Method mCancel = nm.getClass().getMethod("cancelNotificationWithTag",
                        String.class, String.class, String.class, int.class, int.class);
                mCancel.invoke(nm, "android", "android", TAG, SYS_NOTIF_ID, 0);
                return true;
            } catch (Throwable ignored) {
                return false;
            }
        }

        private void postAsShell(String title, String body) {
            try {
                ensureNotifDex();
                String webuiTarget = resolveWebUiTarget(MOD_ID);
                String cmdStr = "CLASSPATH=" + NOTIF_DEX_TMP
                        + " /system/bin/app_process /system/bin DynEqService --post-notif "
                        + shQuote(title) + " " + shQuote(body)
                        + (webuiTarget.isEmpty() ? "" : " " + shQuote(webuiTarget));
                ProcessBuilder pb = new ProcessBuilder("su", "1000", "-c", cmdStr);
                pb.redirectErrorStream(true);
                Process p = pb.start();
                StringBuilder out = new StringBuilder();
                try (BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) out.append(line).append(' ');
                }
                int rc = p.waitFor();
                if (rc == 0 && out.toString().contains("OK_NOTIF")) {
                    return;
                }
                // 回退到 cmd notification post
                ensureSilentChannel();
                String fb = "/system/bin/cmd notification post -i " + shQuote(DOLBY_ICON_SPEC)
                        + " -t " + shQuote(title) + " " + TAG + " " + shQuote(body);
                ProcessBuilder pb2 = new ProcessBuilder("su", "2000", "-c", fb);
                pb2.redirectErrorStream(true);
                Process p2 = pb2.start();
                p2.waitFor();
                ensureSilentChannel();
            } catch (Throwable err) {
                log("状态通知发送异常: " + err.getClass().getSimpleName() + ": " + err.getMessage());
            }
        }

        private boolean isNotificationAlive() {
            try {
                ProcessBuilder pb = new ProcessBuilder("/system/bin/cmd", "notification", "list");
                pb.redirectErrorStream(true);
                Process p = pb.start();
                try (BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        if (line.contains("|" + SYS_NOTIF_ID + "|" + TAG + "|")
                                || line.contains("|" + SHELL_NOTIF_ID + "|" + TAG + "|")) {
                            p.waitFor();
                            return true;
                        }
                    }
                }
                p.waitFor();
                return false;
            } catch (Throwable ignored) {
                return true; // 探测异常时不误触发重发
            }
        }

        static String presetZh(String p) {
            if ("dolby_plus".equals(p)) return "杜比精校";
            if ("bass".equals(p)) return "澎湃低音";
            if ("balanced".equals(p)) return "均衡自然";
            if ("punch".equals(p)) return "高能饱满";
            if ("vocal".equals(p)) return "清澈人声";
            if ("bypass".equals(p)) return "原厂直出";
            if (p != null && p.startsWith("slot:")) return "自定义(" + p.substring(5) + ")";
            return "自定义";
        }

        static String dolbyProfileZh(int pid) {
            switch (pid) {
                case 0: return "智能";
                case 1: return "影院";
                case 2: return "音乐";
                case 3: return "自定义";
                case 8: return "人声";
                default: return "情景" + pid;
            }
        }

        void update(boolean enabled, boolean active, String reason, String activeEngine,
                    EngineConfig effCfg, ComputedDsp dsp, DolbyController dolby,
                    BtCodecProbe btCodec, DeviceProbe probe, boolean hpEqOn,
                    int routeType, String routeDeviceName, int vol, int maxVol, int rotation) {
            if (!enabled) {
                if (posted) {
                    posted = false;
                    lastKey = "";
                    clearAsync();
                }
                return;
            }
            boolean isSpk = (routeType == TYPE_BUILTIN_SPEAKER || routeType == TYPE_BUILTIN_SPEAKER_SAFE || routeType == -1);
            int deg = (rotation & 3) * 90;
            boolean isLand = (rotation == 1 || rotation == 3);
            String orientZh = deg + "° " + (isLand ? (rotation == 3 ? "横屏镜像" : "横屏") : (rotation == 2 ? "倒置竖屏" : "竖屏"));
            String title;
            String body;
            String dlbZh = !dolby.available ? "未知"
                    : (dolby.dsOn ? ("开(" + dolbyProfileZh(dolby.profile) + (isSpk ? "" : (dolby.hvEnabled ? "·空间" : "")) + ")") : "直出");
            if (!isSpk) {
                String btTag = "";
                if (btCodec != null && !btCodec.codec.isEmpty()) {
                    String srStr = btCodec.sampleRate > 0
                            ? ((btCodec.sampleRate % 1000 == 0 ? String.valueOf(btCodec.sampleRate / 1000) : String.format(Locale.US, "%.1f", btCodec.sampleRate / 1000.0)) + "k")
                            : "";
                    btTag = btCodec.codec
                            + (srStr.isEmpty() ? "" : (" " + srStr))
                            + (btCodec.bitrateKbps > 0 ? ("/" + btCodec.bitrateKbps + "k") : "");
                }
                String hpMode = (dolby.available && dolby.dsOn && dolby.hvEnabled)
                        ? "杜比空间音频" : (active ? "耳机独立PEQ" : "耳机纯净直出");
                String devLabel = (routeDeviceName != null && !routeDeviceName.isEmpty()) ? routeDeviceName : routeName(routeType);
                String wiredTag = "";
                if (btTag.isEmpty() && probe != null && (routeType == 3 || routeType == 4 || routeType == 11 || routeType == 22)) {
                    if (probe.wiredSampleRate > 0) {
                        String srStr = (probe.wiredSampleRate % 1000 == 0)
                                ? String.valueOf(probe.wiredSampleRate / 1000)
                                : String.format(Locale.US, "%.1f", probe.wiredSampleRate / 1000.0);
                        wiredTag = srStr + "k" + (probe.wiredBits > 0 ? ("/" + probe.wiredBits + "bit") : "");
                    } else if (probe.wiredHiFiOn) {
                        wiredTag = "Hi-Fi";
                    }
                }
                title = !btTag.isEmpty()
                        ? (hpMode + " · " + devLabel + " · " + btTag)
                        : (hpMode + " · " + devLabel + (wiredTag.isEmpty() ? "" : (" · " + wiredTag)));
                String peqZh = active ? ("耳机PEQ开(" + ("native_iir".equals(activeEngine) ? "1.5ms" : "兼容") + ")")
                        : (hpEqOn ? "耳机PEQ待机" : "耳机PEQ关");
                body = "杜比:" + dlbZh + " | " + peqZh + " | 音量:" + vol + "/" + maxVol;
            } else {
                String stateZh;
                if (active) {
                    stateZh = "音效生效 · " + presetZh(effCfg.preset);
                } else if ("CALL_MODE".equals(reason)) {
                    stateZh = "通话/语音自动旁路";
                } else if ("ROUTE_OFF".equals(reason)) {
                    stateZh = "已旁路(" + routeName(routeType) + ")";
                } else if ("MASTER_OFF".equals(reason)) {
                    stateZh = "模块总开关已关闭";
                } else {
                    stateZh = "已旁路(" + reason + ")";
                }
                title = stateZh + " · " + orientZh;
                String engZh = "native_iir".equals(activeEngine) ? "原生1.5ms"
                        : ("compat_fft".equals(activeEngine) ? ("兼容" + effCfg.frameMs + "ms") : "待机");
                String widthZh = (active && "native_iir".equals(activeEngine) && effCfg.width > 0)
                        ? (isLand ? " · 横屏拓宽生效" : " · 竖屏拓宽收回") : "";
                body = "引擎:" + engZh + " | 杜比:" + dlbZh + " | 音量:" + vol + "/" + maxVol + widthZh;
            }
            String key = title + "\n" + body;
            lastTitle = title;
            lastBody = body;
            if (key.equals(lastKey)) {
                // 像 Scene 一样常驻守护：每隔 2.5s 检查通知是否被手动划走，划走则静默重新拉起
                long now = System.currentTimeMillis();
                if (posted && !checkingAlive && (now - lastAliveCheckMs >= 2500L)) {
                    lastAliveCheckMs = now;
                    checkingAlive = true;
                    final String rTitle = lastTitle;
                    final String rBody = lastBody;
                    Thread guard = new Thread(() -> {
                        try {
                            if (!isNotificationAlive()) {
                                postAsShell(rTitle, rBody);
                            }
                        } finally {
                            checkingAlive = false;
                        }
                    }, "spkeq-notify-guard");
                    guard.setDaemon(true);
                    guard.start();
                }
                return;
            }
            lastKey = key;
            lastAliveCheckMs = System.currentTimeMillis();
            posted = true;
            final String fTitle = title;
            final String fBody = body;
            Thread t = new Thread(() -> postAsShell(fTitle, fBody), "spkeq-notify");
            t.setDaemon(true);
            t.start();
        }

        void clearAsync() {
            Thread t = new Thread(() -> {
                try {
                    ensureNotifDex();
                    ProcessBuilder pb = new ProcessBuilder("su", "1000", "-c",
                            "CLASSPATH=" + NOTIF_DEX_TMP + " /system/bin/app_process /system/bin DynEqService --cancel-notif");
                    pb.redirectErrorStream(true);
                    Process p = pb.start();
                    p.waitFor();
                } catch (Throwable ignored) {}
                try {
                    Object nm = getNotificationManager();
                    if (nm != null) {
                        Method mCancel = nm.getClass().getMethod("cancelNotificationWithTag",
                                String.class, String.class, String.class, int.class, int.class);
                        mCancel.invoke(nm, "com.android.shell", "com.android.shell", TAG, SHELL_NOTIF_ID, 0);
                    }
                } catch (Throwable ignored) {}
            }, "spkeq-notify-off");
            t.setDaemon(true);
            t.start();
        }
    }

    // -------------------------------------------------------------------------
    // 蓝牙 A2DP 编解码器 & lhdcv5-xaga 协同状态探测（零音频侵入，5 秒节流）
    // -------------------------------------------------------------------------
    static final class BtCodecProbe {
        static final class SelectableCodec {
            int type;
            String name;
            int srMask;
            int bitsMask;
            int prio;
        }

        static final class BtProfile {
            String addr;
            String name;
            int codecType;
            int srMask;
            int bitsMask;
            long s1;
        }

        static final String BT_PROFILES_CONF = "/data/adb/xaga-spk-eq/bt_profiles.conf";
        static final String BT_SAVE_PREF_FLAG = "/data/adb/xaga-spk-eq/bt_save_pref.flag";

        String codec = "";
        int codecType = -1;
        int sampleRate = 0;
        int sampleRateMask = 0;
        int bits = 0;
        int bitsMask = 0;
        int bitrateKbps = 0;
        long codecSpecific1 = 0L;
        String qualityMode = "";
        int localMaxSr = 0;
        boolean lhdcModActive = false;
        String deviceAddr = "";
        String deviceName = "";
        long droppedTotal = -1L;
        int droppedDelta = 0;
        int queueLen = 0;
        String linkHealth = "good";
        String savedSummary = "";
        String autoNote = "";
        long lastPollMs = 0L;
        long fastPollUntilMs = 0L;
        long btConnectedAtMs = 0L;
        String restoredAddr = "";
        String appBtOverrideMode = "";
        long appBtSavedS1 = -1L;
        long smartOrigS1 = -1L;
        int smartBadStreak = 0;
        long smartGoodSinceMs = 0L;
        long lastAutoApplyMs = 0L;
        List<SelectableCodec> selectable = new ArrayList<>();

        private static String s1ShortLabel(int type, long s1) {
            if (type == 12 || type == 10 || type == 9) {
                if (s1 == 32771L) return "900k";
                if (s1 == 32770L) return "500k";
                if (s1 == 32769L) return "400k";
                if (s1 == 32768L) return "256k";
                if (s1 == 32772L) return "ABR";
            } else if (type == 4) {
                if (s1 == 1000L) return "990k";
                if (s1 == 1001L) return "660k";
                if (s1 == 1002L) return "330k";
                if (s1 == 1003L) return "ABR";
            }
            return "";
        }

        private static String codecShortName(int type) {
            switch (type) {
                case 12: return "LHDC V5";
                case 10: return "LHDC V3";
                case 9: return "LHDC V2";
                case 4: return "LDAC";
                case 3: return "aptX HD";
                case 2: return "aptX";
                case 1: return "AAC";
                case 0: return "SBC";
                default: return "Codec#" + type;
            }
        }

        private static String formatProfileSummary(BtProfile p) {
            if (p == null) return "";
            int sr = maxSrFromMask(p.srMask);
            String srTxt = sr > 0 ? ((sr % 1000 == 0 ? String.valueOf(sr / 1000) : String.format(Locale.US, "%.1f", sr / 1000.0)) + "kHz") : "";
            int b = (p.bitsMask & 0x04) != 0 ? 32 : ((p.bitsMask & 0x02) != 0 ? 24 : ((p.bitsMask & 0x01) != 0 ? 16 : 0));
            String q = s1ShortLabel(p.codecType, p.s1);
            StringBuilder sb = new StringBuilder(codecShortName(p.codecType));
            if (!srTxt.isEmpty()) sb.append(" · ").append(srTxt);
            if (b > 0) sb.append("/").append(b).append("bit");
            if (!q.isEmpty()) sb.append(" · ").append(q);
            return sb.toString();
        }

        private static Map<String, BtProfile> loadProfiles() {
            Map<String, BtProfile> map = new LinkedHashMap<>();
            String txt = readText(BT_PROFILES_CONF);
            if (txt == null) return map;
            for (String raw : txt.split("\n")) {
                String line = raw.replace("\r", "").trim();
                if (line.isEmpty() || line.startsWith("#")) continue;
                String[] ps = line.split("\\|", 6);
                if (ps.length < 6) continue;
                try {
                    BtProfile p = new BtProfile();
                    p.addr = ps[0].trim();
                    p.name = ps[1].trim();
                    p.codecType = Integer.parseInt(ps[2].trim());
                    p.srMask = Integer.parseInt(ps[3].trim());
                    p.bitsMask = Integer.parseInt(ps[4].trim());
                    p.s1 = Long.parseLong(ps[5].trim());
                    if (!p.addr.isEmpty()) map.put(p.addr, p);
                } catch (Throwable ignored) {}
            }
            return map;
        }

        private static void saveProfile(BtProfile prof) {
            if (prof == null || prof.addr == null || prof.addr.isEmpty()) return;
            Map<String, BtProfile> map = loadProfiles();
            map.put(prof.addr, prof);
            StringBuilder sb = new StringBuilder();
            for (BtProfile p : map.values()) {
                String cleanName = (p.name == null ? "" : p.name).replace("|", " ").replace("\n", " ").replace("\r", "");
                sb.append(p.addr).append('|').append(cleanName).append('|')
                  .append(p.codecType).append('|').append(p.srMask).append('|')
                  .append(p.bitsMask).append('|').append(p.s1).append('\n');
            }
            try {
                File tmp = new File(BT_PROFILES_CONF + ".tmp");
                try (FileOutputStream fos = new FileOutputStream(tmp)) {
                    fos.write(sb.toString().getBytes(StandardCharsets.UTF_8));
                }
                tmp.renameTo(new File(BT_PROFILES_CONF));
            } catch (Throwable ignored) {}
        }

        private void applyAsyncNoSave(final int t, final int srM, final int btM, final long s1, final String note) {
            lastAutoApplyMs = System.currentTimeMillis();
            fastPollUntilMs = lastAutoApplyMs + 3000L;
            autoNote = note != null ? note : "";
            log("蓝牙自动调节: " + autoNote + " (type=" + t + " sr=" + srM + " bits=" + btM + " s1=" + s1 + ")");
            new Thread(() -> {
                try {
                    String spkeqBin = "/data/adb/modules/xaga_spk_eq/bin/spkeq";
                    if (!new File(spkeqBin).exists()) return;
                    Process p = new ProcessBuilder("sh", spkeqBin, "btcodec", "--nosave",
                            String.valueOf(t), String.valueOf(srM), String.valueOf(btM), String.valueOf(s1))
                            .redirectErrorStream(true).start();
                    p.waitFor(4, java.util.concurrent.TimeUnit.SECONDS);
                    try { p.destroy(); } catch (Throwable ignored) {}
                } catch (Throwable ignored) {}
            }, "bt-auto-codec").start();
        }

        void consumeSavePrefFlag() {
            File sf = new File(BT_SAVE_PREF_FLAG);
            if (!sf.exists()) return;
            String txt = readText(BT_SAVE_PREF_FLAG);
            try { sf.delete(); } catch (Throwable ignored) {}
            if (txt == null || deviceAddr.isEmpty()) return;
            String[] ps = txt.trim().split("\\s+");
            if (ps.length < 4) return;
            try {
                BtProfile p = new BtProfile();
                p.addr = deviceAddr;
                p.name = deviceName;
                p.codecType = Integer.parseInt(ps[0]);
                p.srMask = Integer.parseInt(ps[1]);
                p.bitsMask = Integer.parseInt(ps[2]);
                p.s1 = Long.parseLong(ps[3]);
                saveProfile(p);
                savedSummary = formatProfileSummary(p);
                smartOrigS1 = -1L;
                smartBadStreak = 0;
                autoNote = "";
                log("已记住耳机偏好 [" + (deviceName.isEmpty() ? deviceAddr : deviceName) + "] -> " + savedSummary);
            } catch (Throwable ignored) {}
        }

        void autoManage(boolean isBt, EngineConfig cfg, AppRule activeRule) {
            if (!isBt) {
                btConnectedAtMs = 0L;
                restoredAddr = "";
                appBtOverrideMode = "";
                appBtSavedS1 = -1L;
                smartOrigS1 = -1L;
                smartBadStreak = 0;
                smartGoodSinceMs = 0L;
                autoNote = "";
                return;
            }
            consumeSavePrefFlag();
            long now = System.currentTimeMillis();
            if (btConnectedAtMs == 0L) btConnectedAtMs = now;
            if (deviceAddr.isEmpty() || codecType < 0) return;

            Map<String, BtProfile> profs = loadProfiles();
            BtProfile saved = profs.get(deviceAddr);
            savedSummary = formatProfileSummary(saved);

            // 1) 重连自动恢复该耳机偏好（连接稳定 1.2s 后执行一次）
            if (cfg.btAutoRestore && saved != null && !deviceAddr.equals(restoredAddr) && (now - btConnectedAtMs >= 1200L)) {
                restoredAddr = deviceAddr;
                boolean needRestore = (saved.codecType != codecType)
                        || (saved.srMask > 0 && saved.srMask != sampleRateMask)
                        || (saved.bitsMask > 0 && saved.bitsMask != bitsMask)
                        || (saved.s1 > 0L && saved.s1 != codecSpecific1);
                if (needRestore && (now - lastAutoApplyMs >= 2500L)) {
                    applyAsyncNoSave(saved.codecType, saved.srMask, saved.bitsMask, saved.s1,
                            "已按记忆恢复：" + savedSummary);
                    return;
                }
            }

            // 2) 前台 App 规则联动蓝牙低延迟 / 高音质
            String wantBtMode = (cfg.appAuto && activeRule != null) ? activeRule.btMode : "";
            boolean isLhdc = (codecType == 12 || codecType == 10 || codecType == 9);
            boolean isLdac = (codecType == 4);
            if ((isLhdc || isLdac) && !wantBtMode.equals(appBtOverrideMode) && (now - lastAutoApplyMs >= 2500L)) {
                if ("lowlat".equals(wantBtMode)) {
                    if (appBtOverrideMode.isEmpty()) {
                        appBtSavedS1 = (smartOrigS1 > 0L) ? smartOrigS1 : codecSpecific1;
                    }
                    long lowS1 = isLhdc ? 32768L : 1002L;
                    appBtOverrideMode = "lowlat";
                    if (codecSpecific1 != lowS1) {
                        applyAsyncNoSave(codecType, sampleRateMask, bitsMask, lowS1,
                                "App 联动低延迟 (" + (activeRule != null ? activeRule.label : "") + ")");
                        return;
                    }
                } else if ("hires".equals(wantBtMode)) {
                    long hiS1 = (saved != null && saved.codecType == codecType && saved.s1 > 0L && saved.s1 != 32768L && saved.s1 != 1002L)
                            ? saved.s1 : (isLhdc ? 32770L : 1000L);
                    appBtOverrideMode = "hires";
                    if (codecSpecific1 != hiS1) {
                        applyAsyncNoSave(codecType, sampleRateMask, bitsMask, hiS1,
                                "App 联动高音质 (" + (activeRule != null ? activeRule.label : "") + ")");
                        return;
                    }
                } else {
                    // 退出低延迟 App，恢复先前或已保存的高音质码率
                    long restoreS1 = appBtSavedS1 > 0L ? appBtSavedS1
                            : ((saved != null && saved.codecType == codecType && saved.s1 > 0L) ? saved.s1 : -1L);
                    appBtOverrideMode = "";
                    appBtSavedS1 = -1L;
                    if (restoreS1 > 0L && restoreS1 != codecSpecific1) {
                        applyAsyncNoSave(codecType, sampleRateMask, bitsMask, restoreS1,
                                "退出游戏已恢复 " + s1ShortLabel(codecType, restoreS1));
                        return;
                    }
                }
            }

            // 3) 强干扰智能防卡顿「聪明降档」（仅降一档防掉至 256k，稳定 20s 后自动回升）
            if (!cfg.btSmartAbr || !"lowlat".equals(appBtOverrideMode)) {
                if (cfg.btSmartAbr && (isLhdc || isLdac) && (now - lastAutoApplyMs >= 4000L)) {
                    if ("poor".equals(linkHealth)) {
                        smartBadStreak++;
                        smartGoodSinceMs = 0L;
                        if (smartBadStreak >= 2) {
                            smartBadStreak = 0;
                            long stepDown = -1L;
                            if (isLhdc && codecSpecific1 == 32771L) stepDown = 32770L; // 900k -> 500k
                            else if (isLhdc && codecSpecific1 == 32770L) stepDown = 32769L; // 500k -> 400k
                            else if (isLdac && codecSpecific1 == 1000L) stepDown = 1001L; // 990k -> 660k
                            if (stepDown > 0L) {
                                if (smartOrigS1 < 0L) smartOrigS1 = codecSpecific1;
                                applyAsyncNoSave(codecType, sampleRateMask, bitsMask, stepDown,
                                        "链路干扰已自动降一档至 " + s1ShortLabel(codecType, stepDown));
                            }
                        }
                    } else if ("good".equals(linkHealth)) {
                        smartBadStreak = 0;
                        if (smartOrigS1 > 0L && smartOrigS1 != codecSpecific1) {
                            if (smartGoodSinceMs == 0L) smartGoodSinceMs = now;
                            else if (now - smartGoodSinceMs >= 20000L) {
                                long targetUp = smartOrigS1;
                                smartOrigS1 = -1L;
                                smartGoodSinceMs = 0L;
                                applyAsyncNoSave(codecType, sampleRateMask, bitsMask, targetUp,
                                        "链路恢复已自动回升至 " + s1ShortLabel(codecType, targetUp));
                            }
                        } else {
                            smartGoodSinceMs = 0L;
                        }
                    } else {
                        smartGoodSinceMs = 0L;
                    }
                } else {
                    smartBadStreak = 0;
                    smartGoodSinceMs = 0L;
                }
            }
        }

        void checkLhdcMod() {
            lhdcModActive = new File("/data/vendor/lhdcv5/shim.so").exists()
                    || (new File("/data/adb/modules/lhdcv5-real").isDirectory()
                        && !new File("/data/adb/modules/lhdcv5-real/disable").exists());
        }

        private static String extractBetween(String s, String prefix, String endChars) {
            int idx = s.indexOf(prefix);
            if (idx < 0) return "";
            int st = idx + prefix.length();
            int ed = st;
            while (ed < s.length() && endChars.indexOf(s.charAt(ed)) < 0) ed++;
            return s.substring(st, ed).trim();
        }

        private static int parseFirstInt(String s) {
            if (s == null) return 0;
            int n = 0;
            boolean found = false;
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (c >= '0' && c <= '9') {
                    n = n * 10 + (c - '0');
                    found = true;
                } else if (found) {
                    break;
                }
            }
            return found ? n : 0;
        }

        private static int parseHexOrInt(String s) {
            if (s == null) return 0;
            s = s.trim();
            int lp = s.indexOf('(');
            if (lp >= 0) s = s.substring(0, lp).trim();
            try {
                if (s.startsWith("0x") || s.startsWith("0X")) {
                    return Integer.parseInt(s.substring(2), 16);
                }
                return Integer.parseInt(s);
            } catch (Throwable ignored) {
                return 0;
            }
        }

        private static int maxSrFromMask(int mask) {
            if ((mask & 0x20) != 0) return 192000;
            if ((mask & 0x10) != 0) return 176400;
            if ((mask & 0x08) != 0) return 96000;
            if ((mask & 0x04) != 0) return 88200;
            if ((mask & 0x02) != 0) return 48000;
            if ((mask & 0x01) != 0) return 44100;
            return 0;
        }

        private static List<SelectableCodec> parseCapsArray(String line, String key) {
            List<SelectableCodec> out = new ArrayList<>();
            int idx = line.indexOf(key);
            if (idx < 0) return out;
            int lb = line.indexOf('[', idx);
            if (lb < 0) return out;
            int rb = line.indexOf(']', lb);
            if (rb < 0) return out;
            String arr = line.substring(lb + 1, rb);
            int pos = 0;
            while (pos < arr.length()) {
                int ob = arr.indexOf('{', pos);
                if (ob < 0) break;
                int cb = arr.indexOf('}', ob);
                if (cb < 0) break;
                String item = arr.substring(ob + 1, cb);
                pos = cb + 1;
                String cn = extractBetween(item, "codecName:", ",}");
                String ctS = extractBetween(item, "mCodecType:", ",}");
                String cpS = extractBetween(item, "mCodecPriority:", ",}");
                String srS = extractBetween(item, "mSampleRate:", ",}");
                String btS = extractBetween(item, "mBitsPerSample:", ",}");
                if (cn.isEmpty() || ctS.isEmpty()) continue;
                SelectableCodec sc = new SelectableCodec();
                sc.name = cn;
                sc.type = parseHexOrInt(ctS);
                sc.prio = parseHexOrInt(cpS);
                sc.srMask = parseHexOrInt(srS);
                sc.bitsMask = parseHexOrInt(btS);
                boolean dup = false;
                for (SelectableCodec ex : out) {
                    if (ex.type == sc.type) { dup = true; break; }
                }
                if (!dup) out.add(sc);
            }
            Collections.sort(out, (a, b) -> Integer.compare(b.prio, a.prio));
            return out;
        }

        boolean poll(boolean isBt, boolean force) {
            long now = System.currentTimeMillis();
            File rf = new File("/data/adb/xaga-spk-eq/bt_refresh.flag");
            if (rf.exists()) {
                try { rf.delete(); } catch (Throwable ignored) {}
                force = true;
                fastPollUntilMs = now + 2800L;
            }
            if (!isBt) {
                checkLhdcMod();
                if (!codec.isEmpty() || sampleRate != 0 || bits != 0 || bitrateKbps != 0 || !selectable.isEmpty()) {
                    codec = "";
                    codecType = -1;
                    sampleRate = 0;
                    sampleRateMask = 0;
                    bits = 0;
                    bitsMask = 0;
                    bitrateKbps = 0;
                    codecSpecific1 = 0L;
                    qualityMode = "";
                    localMaxSr = 0;
                    deviceAddr = "";
                    deviceName = "";
                    droppedTotal = -1L;
                    droppedDelta = 0;
                    queueLen = 0;
                    linkHealth = "good";
                    savedSummary = "";
                    selectable = new ArrayList<>();
                    lastPollMs = now;
                    return true;
                }
                return false;
            }
            long interval = (now < fastPollUntilMs) ? 450L : 2000L;
            if (!force && now - lastPollMs < interval) return false;
            lastPollMs = now;
            checkLhdcMod();

            String pCodec = codec;
            int pType = codecType;
            int pSr = sampleRate;
            int pBits = bits;
            int pBr = bitrateKbps;
            long pS1 = codecSpecific1;
            String pQm = qualityMode;
            int pSelSz = selectable.size();

            String nCodec = "";
            int nType = -1;
            int nSr = 0;
            int nSrMask = 0;
            int nBits = 0;
            int nBitsMask = 0;
            int nBr = 0;
            long nS1 = 0L;
            String nQm = "";
            String nActiveSuffix = "";
            String nAddr = "";
            String nName = "";
            long nDropped = -1L;
            int nQueue = 0;
            boolean inBonded = false;
            Map<String, String[]> bondedBySuffix = new LinkedHashMap<>();
            boolean sectionValid = false;
            List<SelectableCodec> nSel = new ArrayList<>();
            List<SelectableCodec> nLoc = new ArrayList<>();
            Process proc = null;
            try {
                proc = new ProcessBuilder("dumpsys", "bluetooth_manager").redirectErrorStream(true).start();
                try (BufferedReader br = new BufferedReader(new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) {
                        String trimmed = line.trim();
                        if (trimmed.equals("Bonded devices:")) {
                            inBonded = true;
                            continue;
                        } else if (inBonded) {
                            if (trimmed.isEmpty() || !trimmed.contains(":")) {
                                inBonded = false;
                            } else if (trimmed.length() >= 17 && trimmed.charAt(2) == ':' && trimmed.charAt(5) == ':') {
                                String mac = trimmed.substring(0, 17).toUpperCase(Locale.US);
                                String nm = "";
                                int rb = trimmed.indexOf(']');
                                if (rb > 0 && rb + 1 < trimmed.length()) nm = trimmed.substring(rb + 1).trim();
                                String suf = mac.substring(mac.length() - 5);
                                bondedBySuffix.put(suf, new String[]{ mac, nm });
                                continue;
                            }
                        }
                        if (line.contains("A2dpStateMachine for ") && line.contains("(Active)")) {
                            String rawMac = extractBetween(line, "A2dpStateMachine for ", " ");
                            if (rawMac.length() >= 5) nActiveSuffix = rawMac.substring(rawMac.length() - 5).toUpperCase(Locale.US);
                        } else if (nActiveSuffix.isEmpty() && line.contains("mActiveDevice:")) {
                            String rawMac = extractBetween(line, "mActiveDevice:", " ");
                            if (rawMac.length() >= 5 && !rawMac.equalsIgnoreCase("null")) {
                                nActiveSuffix = rawMac.substring(rawMac.length() - 5).toUpperCase(Locale.US);
                            }
                        }
                        if (line.contains("mCodecConfig:") && line.contains("codecName:") && !line.contains("0x0(NONE)")) {
                            String cn = extractBetween(line, "codecName:", ",}");
                            String ctS = extractBetween(line, "mCodecType:", ",}");
                            String srParen = extractBetween(line, "mSampleRate:", ",}");
                            String btParen = extractBetween(line, "mBitsPerSample:", ",}");
                            String s1S = extractBetween(line, "mCodecSpecific1:", ",}");
                            int sr = 0;
                            int lp = srParen.indexOf('(');
                            if (lp >= 0) sr = parseFirstInt(srParen.substring(lp + 1));
                            int b = 0;
                            int bp = btParen.indexOf('(');
                            if (bp >= 0) b = parseFirstInt(btParen.substring(bp + 1));
                            if (!cn.isEmpty()) {
                                nCodec = cn;
                                if (!ctS.isEmpty()) nType = parseHexOrInt(ctS);
                                if (sr > 0) nSr = sr;
                                nSrMask = parseHexOrInt(srParen);
                                if (b > 0) nBits = b;
                                nBitsMask = parseHexOrInt(btParen);
                                if (!s1S.isEmpty()) {
                                    try { nS1 = Long.parseLong(s1S.trim()); } catch (Throwable ignored) {}
                                }
                            }
                            if (line.contains("mCodecsSelectableCapabilities:[")) {
                                List<SelectableCodec> scs = parseCapsArray(line, "mCodecsSelectableCapabilities:");
                                if (!scs.isEmpty()) nSel = scs;
                            }
                            if (line.contains("mCodecsLocalCapabilities:[")) {
                                List<SelectableCodec> lcs = parseCapsArray(line, "mCodecsLocalCapabilities:");
                                if (!lcs.isEmpty()) nLoc = lcs;
                            }
                        } else if (nCodec.isEmpty() && line.contains("Current Codec:")) {
                            String cn = line.substring(line.indexOf("Current Codec:") + 14).trim();
                            if (!cn.isEmpty() && !"NONE".equalsIgnoreCase(cn)) nCodec = cn;
                        } else if (line.startsWith("A2DP ") && line.contains(" State:")) {
                            sectionValid = false;
                        } else if (line.contains("Config: Rate=")) {
                            sectionValid = true;
                        } else if (sectionValid && line.contains("Packet counts (expected/dropped)")) {
                            int sl = line.lastIndexOf('/');
                            if (sl > 0) nDropped = parseFirstInt(line.substring(sl + 1));
                        } else if (sectionValid && line.contains("saved transmit queue length")) {
                            int col = line.indexOf(':');
                            if (col > 0) nQueue = parseFirstInt(line.substring(col + 1));
                        } else if (sectionValid && (line.contains("LHDC quality mode") || line.contains("LDAC quality mode"))) {
                            int col = line.indexOf(':');
                            if (col > 0) {
                                String qv = line.substring(col + 1).trim();
                                if (!qv.isEmpty()) nQm = qv;
                            }
                        } else if (sectionValid && line.contains("transmission bitrate (Kbps)")) {
                            int col = line.indexOf(':');
                            if (col > 0) {
                                String val = line.substring(col + 1).trim();
                                if (!val.startsWith("-")) {
                                    int k = parseFirstInt(val);
                                    if (k >= 10000) k = k / 1000; // LHDC V5 实际以 bps 输出 (400000 -> 400)
                                    if (k > 0) nBr = k;
                                }
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {
            } finally {
                if (proc != null) {
                    try { proc.destroy(); } catch (Throwable ignored) {}
                }
            }
            if (!nActiveSuffix.isEmpty()) {
                String[] info = bondedBySuffix.get(nActiveSuffix);
                if (info != null) {
                    nAddr = info[0];
                    nName = info[1];
                } else {
                    nAddr = "XX:XX:XX:XX:" + nActiveSuffix;
                }
            }
            int nLocalMax = 0;
            for (SelectableCodec lc : nLoc) {
                if (lc.type == nType) {
                    nLocalMax = maxSrFromMask(lc.srMask);
                    break;
                }
            }
            int nDropDelta = 0;
            if (nDropped >= 0L && droppedTotal >= 0L && nDropped >= droppedTotal && nAddr.equals(deviceAddr)) {
                nDropDelta = (int) Math.min(9999L, nDropped - droppedTotal);
            }
            String nHealth = (nDropDelta >= 15 || nQueue >= 4) ? "poor"
                    : ((nDropDelta >= 4 || nQueue >= 2) ? "warn" : "good");
            String pHealth = linkHealth;
            String pAddr = deviceAddr;
            codec = nCodec;
            codecType = nType;
            sampleRate = nSr;
            sampleRateMask = nSrMask;
            bits = nBits;
            bitsMask = nBitsMask;
            bitrateKbps = nBr;
            codecSpecific1 = nS1;
            qualityMode = nQm;
            localMaxSr = nLocalMax;
            deviceAddr = nAddr;
            deviceName = nName;
            droppedTotal = nDropped;
            droppedDelta = nDropDelta;
            queueLen = nQueue;
            linkHealth = nHealth;
            selectable = nSel;
            return !codec.equals(pCodec) || codecType != pType || sampleRate != pSr
                    || bits != pBits || bitrateKbps != pBr || codecSpecific1 != pS1
                    || !qualityMode.equals(pQm) || !linkHealth.equals(pHealth)
                    || !deviceAddr.equals(pAddr) || selectable.size() != pSelSz;
        }

        private static int highestBit(int mask, int[] order) {
            for (int b : order) {
                if ((mask & b) != 0) return b;
            }
            return 0;
        }

        // 以 system(1000) 身份直接通过 IBluetoothA2dp 切换当前耳机编码协议/采样率/位深
        static boolean setPreferenceAsSystem(String[] args) {
            try {
                Class<?> sm = Class.forName("android.os.ServiceManager");
                Object bm = Class.forName("android.bluetooth.IBluetoothManager$Stub")
                        .getMethod("asInterface", android.os.IBinder.class)
                        .invoke(null, sm.getMethod("getService", String.class).invoke(null, "bluetooth_manager"));
                if (bm == null) { System.out.println("ERR_BTCODEC no_bluetooth_manager"); return false; }

                final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
                final android.os.IBinder[] ab = new android.os.IBinder[1];
                android.os.Binder raw = new android.os.Binder() {
                    @Override
                    protected boolean onTransact(int code, android.os.Parcel data, android.os.Parcel reply, int flags) throws android.os.RemoteException {
                        if (code == 1) {
                            data.enforceInterface("android.bluetooth.IBluetoothProfileServiceConnection");
                            if (data.readInt() != 0) android.content.ComponentName.CREATOR.createFromParcel(data);
                            ab[0] = data.readStrongBinder();
                            latch.countDown();
                            return true;
                        }
                        return super.onTransact(code, data, reply, flags);
                    }
                };
                Class<?> cIf = Class.forName("android.bluetooth.IBluetoothProfileServiceConnection");
                Object conn = Class.forName("android.bluetooth.IBluetoothProfileServiceConnection$Stub")
                        .getMethod("asInterface", android.os.IBinder.class).invoke(null, raw);
                Boolean bound = (Boolean) bm.getClass()
                        .getMethod("bindBluetoothProfileService", int.class, String.class, cIf)
                        .invoke(bm, 2, "android.bluetooth.IBluetoothA2dp", conn);
                if (!Boolean.TRUE.equals(bound) || !latch.await(3, java.util.concurrent.TimeUnit.SECONDS) || ab[0] == null) {
                    System.out.println("ERR_BTCODEC bind_a2dp_timeout");
                    return false;
                }
                try {
                    Object a2dp = Class.forName("android.bluetooth.IBluetoothA2dp$Stub")
                            .getMethod("asInterface", android.os.IBinder.class).invoke(null, ab[0]);
                    int uid = android.os.Process.myUid();
                    android.content.AttributionSource attr = new android.content.AttributionSource.Builder(uid)
                            .setPackageName("android").build();
                    Class<?> srr = Class.forName("com.android.bluetooth.x.com.android.modules.utils.SynchronousResultReceiver");

                    Object r1 = srr.getMethod("get").invoke(null);
                    a2dp.getClass().getMethod("getActiveDevice", android.content.AttributionSource.class, srr)
                            .invoke(a2dp, attr, r1);
                    Object v1 = srr.getMethod("awaitResultNoInterrupt", java.time.Duration.class)
                            .invoke(r1, java.time.Duration.ofSeconds(3));
                    android.bluetooth.BluetoothDevice dev = (android.bluetooth.BluetoothDevice)
                            v1.getClass().getMethod("getValue", Object.class).invoke(v1, (Object) null);
                    if (dev == null) { System.out.println("ERR_BTCODEC no_active_device"); return false; }

                    Object r2 = srr.getMethod("get").invoke(null);
                    a2dp.getClass().getMethod("getCodecStatus", android.bluetooth.BluetoothDevice.class,
                            android.content.AttributionSource.class, srr).invoke(a2dp, dev, attr, r2);
                    Object v2 = srr.getMethod("awaitResultNoInterrupt", java.time.Duration.class)
                            .invoke(r2, java.time.Duration.ofSeconds(3));
                    Object st = v2.getClass().getMethod("getValue", Object.class).invoke(v2, (Object) null);
                    if (st == null) { System.out.println("ERR_BTCODEC no_codec_status"); return false; }

                    Object cur = st.getClass().getMethod("getCodecConfig").invoke(st);
                    int curType = ((Integer) cur.getClass().getMethod("getCodecType").invoke(cur)).intValue();
                    int curSr = ((Integer) cur.getClass().getMethod("getSampleRate").invoke(cur)).intValue();
                    int curBits = ((Integer) cur.getClass().getMethod("getBitsPerSample").invoke(cur)).intValue();
                    int curCh = ((Integer) cur.getClass().getMethod("getChannelMode").invoke(cur)).intValue();
                    long s1 = ((Long) cur.getClass().getMethod("getCodecSpecific1").invoke(cur)).longValue();
                    long s2 = ((Long) cur.getClass().getMethod("getCodecSpecific2").invoke(cur)).longValue();
                    long s3 = ((Long) cur.getClass().getMethod("getCodecSpecific3").invoke(cur)).longValue();
                    long s4 = ((Long) cur.getClass().getMethod("getCodecSpecific4").invoke(cur)).longValue();

                    int targetType = curType;
                    int targetSr = curSr;
                    int targetBits = curBits;
                    long reqS1 = -1L;
                    int[] srOrder = { 0x20, 0x10, 0x08, 0x04, 0x02, 0x01 };
                    int[] btOrder = { 0x04, 0x02, 0x01 };

                    if (args.length >= 2 && "best".equalsIgnoreCase(args[1])) {
                        @SuppressWarnings("unchecked")
                        List<Object> caps = (List<Object>) st.getClass().getMethod("getCodecsSelectableCapabilities").invoke(st);
                        Object bestCap = null;
                        int bestPrio = Integer.MIN_VALUE;
                        if (caps != null) {
                            for (Object c : caps) {
                                int pr = ((Integer) c.getClass().getMethod("getCodecPriority").invoke(c)).intValue();
                                if (pr > bestPrio) { bestPrio = pr; bestCap = c; }
                            }
                        }
                        if (bestCap != null) {
                            targetType = ((Integer) bestCap.getClass().getMethod("getCodecType").invoke(bestCap)).intValue();
                            int srM = ((Integer) bestCap.getClass().getMethod("getSampleRate").invoke(bestCap)).intValue();
                            int btM = ((Integer) bestCap.getClass().getMethod("getBitsPerSample").invoke(bestCap)).intValue();
                            int hSr = highestBit(srM, srOrder);
                            int hBt = highestBit(btM, btOrder);
                            if (hSr > 0) targetSr = hSr;
                            if (hBt > 0) targetBits = hBt;
                        }
                        if (targetType == 12 || targetType == 10 || targetType == 9) reqS1 = 32771L; // LHDC 900kbps 音质优先
                        else if (targetType == 4) reqS1 = 1000L; // LDAC 990kbps 音质优先
                    } else {
                        int reqType = (args.length >= 2) ? Integer.parseInt(args[1]) : -1;
                        int reqSr = (args.length >= 3) ? Integer.parseInt(args[2]) : 0;
                        int reqBits = (args.length >= 4) ? Integer.parseInt(args[3]) : 0;
                        if (args.length >= 5) reqS1 = Long.parseLong(args[4]);
                        if (reqType >= 0) targetType = reqType;
                        if (reqType >= 0 && reqType != curType && reqSr == 0 && reqBits == 0) {
                            // 切换协议时自动选该协议的最高可用采样率与位深
                            @SuppressWarnings("unchecked")
                            List<Object> caps = (List<Object>) st.getClass().getMethod("getCodecsSelectableCapabilities").invoke(st);
                            if (caps != null) {
                                for (Object c : caps) {
                                    int ct = ((Integer) c.getClass().getMethod("getCodecType").invoke(c)).intValue();
                                    if (ct == targetType) {
                                        int srM = ((Integer) c.getClass().getMethod("getSampleRate").invoke(c)).intValue();
                                        int btM = ((Integer) c.getClass().getMethod("getBitsPerSample").invoke(c)).intValue();
                                        targetSr = highestBit(srM, srOrder);
                                        targetBits = highestBit(btM, btOrder);
                                        break;
                                    }
                                }
                            }
                        } else {
                            if (reqSr > 0) targetSr = reqSr;
                            if (reqBits > 0) targetBits = reqBits;
                        }
                    }

                    boolean sameCodec = (targetType == curType);
                    int ch = sameCodec ? curCh : 2; // STEREO
                    long ns1 = (reqS1 >= 0L) ? reqS1 : (sameCodec ? s1 : 0L);
                    long ns2 = sameCodec ? s2 : 0L;
                    long ns3 = sameCodec ? s3 : 0L;
                    long ns4 = sameCodec ? s4 : 0L;

                    Class<?> ccCls = Class.forName("android.bluetooth.BluetoothCodecConfig");
                    Constructor<?> ccCtor = ccCls.getConstructor(
                            int.class, int.class, int.class, int.class, int.class,
                            long.class, long.class, long.class, long.class);
                    Object newCfg = ccCtor.newInstance(
                            targetType, 1000000 /* CODEC_PRIORITY_HIGHEST */,
                            targetSr, targetBits, ch, ns1, ns2, ns3, ns4);
                    a2dp.getClass().getMethod("setCodecConfigPreference",
                            android.bluetooth.BluetoothDevice.class, ccCls, android.content.AttributionSource.class)
                            .invoke(a2dp, dev, newCfg, attr);
                    System.out.println("OK_BTCODEC type=" + targetType + " srMask=" + targetSr + " bitsMask=" + targetBits + " s1=" + ns1);
                    return true;
                } finally {
                    try {
                        bm.getClass().getMethod("unbindBluetoothProfileService", int.class, cIf).invoke(bm, 2, conn);
                    } catch (Throwable ignored) {}
                }
            } catch (Throwable t) {
                Throwable c = t.getCause() != null ? t.getCause() : t;
                System.out.println("ERR_BTCODEC " + c.getClass().getSimpleName() + ": " + c.getMessage());
                return false;
            }
        }
    }

    static void writeStatusJson(EngineConfig cfg, EngineConfig effCfg, AppRule activeRule,
                                ComputedDsp dsp, PaController pa, BaselineInfo baseline, DolbyController dolby,
                                BtCodecProbe btCodec, DeviceProbe probe,
                                boolean active, String reason, String bypassReason, int audioMode, String activeEngine,
                                boolean nativeAvailable, boolean nativeFused,
                                int routeType, String routeDeviceName, int vol, int maxVol, int rotation) {
        try {
            StringBuilder sb = new StringBuilder(3000);
            sb.append("{\n");
            sb.append("  \"version\": \"").append(VERSION).append("\",\n");
            sb.append("  \"pid\": ").append(android.os.Process.myPid()).append(",\n");
            sb.append("  \"active\": ").append(active).append(",\n");
            sb.append("  \"reason\": \"").append(jsonEscape(reason)).append("\",\n");
            sb.append("  \"bypassReason\": \"").append(jsonEscape(bypassReason)).append("\",\n");
            sb.append("  \"audioMode\": ").append(audioMode).append(",\n");
            sb.append("  \"notifyStatus\": ").append(cfg.notifyStatus).append(",\n");
            sb.append("  \"daxEnhance\": ").append(cfg.daxEnhance).append(",\n");
            sb.append("  \"dolbySceneAuto\": ").append(cfg.dolbySceneAuto).append(",\n");
            sb.append("  \"btAutoRestore\": ").append(cfg.btAutoRestore).append(",\n");
            sb.append("  \"btSmartAbr\": ").append(cfg.btSmartAbr).append(",\n");
            sb.append("  \"hpEqOn\": ").append(cfg.hpEqOn).append(",\n");
            sb.append("  \"hpPreset\": \"").append(jsonEscape(cfg.hpPreset)).append("\",\n");
            sb.append("  \"wiredName\": \"").append(jsonEscape(cfg.wiredName != null ? cfg.wiredName : "")).append("\",\n");
            sb.append("  \"engineMode\": \"").append(jsonEscape(cfg.engineMode)).append("\",\n");
            sb.append("  \"activeEngine\": \"").append(jsonEscape(activeEngine)).append("\",\n");
            sb.append("  \"nativeAvailable\": ").append(nativeAvailable).append(",\n");
            sb.append("  \"nativeFused\": ").append(nativeFused).append(",\n");
            sb.append(String.format(Locale.US, "  \"latencyMs\": %.1f,\n",
                    "native_iir".equals(activeEngine) ? 1.5f : (float) effCfg.frameMs));
            sb.append("  \"routeType\": ").append(routeType).append(",\n");
            sb.append("  \"routeName\": \"").append(jsonEscape(routeName(routeType))).append("\",\n");
            sb.append("  \"routeDeviceName\": \"").append(jsonEscape(routeDeviceName != null ? routeDeviceName : "")).append("\",\n");
            sb.append("  \"externalRoute\": ").append(dsp != null && dsp.externalRoute).append(",\n");
            sb.append("  \"masterOff\": ").append(cfg.forceOff).append(",\n");
            sb.append("  \"allDevices\": ").append(cfg.allDevices).append(",\n");
            sb.append("  \"preset\": \"").append(jsonEscape(cfg.preset)).append("\",\n");
            sb.append("  \"appAuto\": ").append(cfg.appAuto).append(",\n");
            String effPreset = (activeRule != null && "bypass".equals(activeRule.target))
                    ? "bypass" : effCfg.preset;
            sb.append("  \"effectivePreset\": \"").append(jsonEscape(effPreset)).append("\",\n");
            sb.append("  \"activeAppPkg\": \"").append(jsonEscape(activeRule != null ? activeRule.pkg : "")).append("\",\n");
            sb.append("  \"activeAppLabel\": \"").append(jsonEscape(activeRule != null ? activeRule.label : "")).append("\",\n");
            sb.append("  \"activeAppTarget\": \"").append(jsonEscape(activeRule != null ? activeRule.target : "")).append("\",\n");
            sb.append("  \"activeAppFrameMs\": ").append(activeRule != null ? activeRule.frameMs : 0).append(",\n");
            sb.append("  \"activeAppVolPct\": ").append(activeRule != null ? activeRule.volPct : -1).append(",\n");
            sb.append("  \"activeAppMbcMode\": \"").append(jsonEscape(activeRule != null ? activeRule.mbcMode : "")).append("\",\n");
            sb.append("  \"drive\": ").append(cfg.drive).append(",\n");
            sb.append("  \"vbass\": ").append(cfg.vbass).append(",\n");
            sb.append("  \"width\": ").append(cfg.width).append(",\n");
            sb.append("  \"mbc\": ").append(cfg.mbcEnabled).append(",\n");
            sb.append("  \"mbcMode\": \"").append(jsonEscape(cfg.mbcMode)).append("\",\n");
            sb.append("  \"effectiveMbcMode\": \"").append(jsonEscape(effCfg.mbcMode)).append("\",\n");
            sb.append("  \"volAdapt\": ").append(cfg.volAdapt).append(",\n");
            sb.append("  \"asym\": ").append(cfg.asym).append(",\n");
            sb.append(String.format(Locale.US, "  \"balPort\": %.1f,\n", cfg.balPort));
            sb.append(String.format(Locale.US, "  \"balLand\": %.1f,\n", cfg.balLand));
            sb.append("  \"isLandscape\": ").append(dsp != null && dsp.isLandscape).append(",\n");
            sb.append("  \"hpfHz\": ").append(Math.round(cfg.hpfHz)).append(",\n");
            sb.append("  \"frameMs\": ").append(cfg.frameMs).append(",\n");
            sb.append("  \"effectiveFrameMs\": ").append(effCfg.frameMs).append(",\n");
            sb.append("  \"paDrive\": ").append(cfg.paDrive).append(",\n");
            sb.append("  \"smoothCustom\": ").append(cfg.smoothCustom).append(",\n");
            sb.append(String.format(Locale.US, "  \"bassTrim\": %.1f,\n", cfg.bassTrim));
            sb.append(String.format(Locale.US, "  \"midTrim\": %.1f,\n", cfg.midTrim));
            sb.append(String.format(Locale.US, "  \"trebleTrim\": %.1f,\n", cfg.trebleTrim));
            sb.append("  \"volume\": ").append(vol).append(",\n");
            sb.append("  \"maxVolume\": ").append(maxVol).append(",\n");
            sb.append("  \"rotation\": ").append(rotation * 90).append(",\n");
            sb.append("  \"swapped\": ").append(dsp != null && dsp.swapped).append(",\n");
            if (dsp != null) {
                sb.append("  \"bandCount\": ").append(dsp.bandCount).append(",\n");
                sb.append(String.format(Locale.US, "  \"binWidthHz\": %.3f,\n", dsp.binWidthHz));
                sb.append(String.format(Locale.US, "  \"effectiveInputGain\": %.2f,\n", dsp.inputGainDb));
                sb.append(String.format(Locale.US, "  \"effectiveHpfHz\": %.1f,\n", dsp.effectiveHpfHz));
                sb.append("  \"limEnabled\": ").append(dsp.limEnabled).append(",\n");
                sb.append(String.format(Locale.US, "  \"effectiveLimThr\": %.2f,\n", dsp.limThresholdDb));
            }
            sb.append("  \"pa\": {\n");
            sb.append("    \"available\": ").append(pa.hwAvailable).append(",\n");
            sb.append("    \"chip\": \"").append(jsonEscape(pa.paChip)).append("\",\n");
            sb.append("    \"status\": \"").append(jsonEscape(pa.paStatus)).append("\",\n");
            sb.append("    \"profile\": \"").append(jsonEscape(pa.tfaProfile)).append("\",\n");
            sb.append("    \"algoEnabled\": ").append(pa.tfaAlgoEnabled).append(",\n");
            sb.append("    \"calReL\": ").append(pa.calReL).append(",\n");
            sb.append("    \"calReR\": ").append(pa.calReR).append(",\n");
            sb.append("    \"appliedTier\": ").append(pa.appliedTier).append(",\n");
            sb.append(String.format(Locale.US, "    \"boostDb\": %.2f,\n", PaController.BOOST_DB[pa.appliedTier]));
            sb.append("    \"battMv\": ").append(pa.battMv).append(",\n");
            sb.append("    \"watchdogTripped\": ").append(pa.watchdogTripped).append("\n");
            sb.append("  },\n");

            sb.append("  \"baseline\": {\n");
            sb.append("    \"status\": \"").append(jsonEscape(baseline.status)).append("\",\n");
            sb.append("    \"sdk\": \"").append(jsonEscape(baseline.sdk)).append("\",\n");
            sb.append("    \"sha256\": \"").append(jsonEscape(baseline.sha256)).append("\",\n");
            sb.append("    \"daxEnhanced\": ").append(baseline.daxEnhanced).append(",\n");
            sb.append("    \"policyHiRes\": ").append(baseline.policyHiRes).append(",\n");
            sb.append("    \"device\": \"").append(jsonEscape(baseline.device)).append("\",\n");
            sb.append("    \"isXaga\": ").append(baseline.isXaga).append("\n");
            sb.append("  },\n");

            sb.append("  \"dolby\": {\n");
            sb.append("    \"available\": ").append(dolby.available).append(",\n");
            sb.append("    \"version\": \"").append(jsonEscape(dolby.version)).append("\",\n");
            sb.append("    \"activeScene\": \"").append(jsonEscape(dolby.activeScene)).append("\",\n");
            sb.append("    \"dsOn\": ").append(dolby.dsOn).append(",\n");
            sb.append("    \"profile\": ").append(dolby.profile).append(",\n");
            sb.append("    \"profileName\": \"").append(jsonEscape(dolby.profileName)).append("\",\n");
            sb.append("    \"ieqPreset\": ").append(dolby.ieqPreset).append(",\n");
            sb.append("    \"deEnabled\": ").append(dolby.deEnabled).append(",\n");
            sb.append("    \"deAmount\": ").append(dolby.deAmount).append(",\n");
            sb.append("    \"vlEnabled\": ").append(dolby.vlEnabled).append(",\n");
            sb.append("    \"vlAmount\": ").append(dolby.vlAmount).append(",\n");
            sb.append("    \"svEnabled\": ").append(dolby.svEnabled).append(",\n");
            sb.append("    \"hvEnabled\": ").append(dolby.hvEnabled).append(",\n");
            sb.append("    \"beEnabled\": ").append(dolby.beEnabled).append(",\n");
            sb.append("    \"rrEnabled\": ").append(dolby.rrEnabled).append(",\n");
            sb.append("    \"rrAmount\": ").append(dolby.rrAmount).append("\n");
            sb.append("  },\n");

            sb.append("  \"btCodec\": {\n");
            sb.append("    \"codec\": \"").append(jsonEscape(btCodec != null ? btCodec.codec : "")).append("\",\n");
            sb.append("    \"codecType\": ").append(btCodec != null ? btCodec.codecType : -1).append(",\n");
            sb.append("    \"sampleRate\": ").append(btCodec != null ? btCodec.sampleRate : 0).append(",\n");
            sb.append("    \"sampleRateMask\": ").append(btCodec != null ? btCodec.sampleRateMask : 0).append(",\n");
            sb.append("    \"bits\": ").append(btCodec != null ? btCodec.bits : 0).append(",\n");
            sb.append("    \"bitsMask\": ").append(btCodec != null ? btCodec.bitsMask : 0).append(",\n");
            sb.append("    \"bitrateKbps\": ").append(btCodec != null ? btCodec.bitrateKbps : 0).append(",\n");
            sb.append("    \"codecSpecific1\": ").append(btCodec != null ? btCodec.codecSpecific1 : 0L).append(",\n");
            sb.append("    \"qualityMode\": \"").append(jsonEscape(btCodec != null ? btCodec.qualityMode : "")).append("\",\n");
            sb.append("    \"localMaxSr\": ").append(btCodec != null ? btCodec.localMaxSr : 0).append(",\n");
            sb.append("    \"lhdcModActive\": ").append(btCodec != null && btCodec.lhdcModActive).append(",\n");
            sb.append("    \"deviceAddr\": \"").append(jsonEscape(btCodec != null ? btCodec.deviceAddr : "")).append("\",\n");
            sb.append("    \"deviceName\": \"").append(jsonEscape(btCodec != null ? btCodec.deviceName : "")).append("\",\n");
            sb.append("    \"droppedDelta\": ").append(btCodec != null ? btCodec.droppedDelta : 0).append(",\n");
            sb.append("    \"queueLen\": ").append(btCodec != null ? btCodec.queueLen : 0).append(",\n");
            sb.append("    \"linkHealth\": \"").append(jsonEscape(btCodec != null ? btCodec.linkHealth : "good")).append("\",\n");
            sb.append("    \"savedSummary\": \"").append(jsonEscape(btCodec != null ? btCodec.savedSummary : "")).append("\",\n");
            sb.append("    \"autoNote\": \"").append(jsonEscape(btCodec != null ? btCodec.autoNote : "")).append("\",\n");
            sb.append("    \"selectable\": [");
            if (btCodec != null && btCodec.selectable != null) {
                for (int i = 0; i < btCodec.selectable.size(); i++) {
                    BtCodecProbe.SelectableCodec sc = btCodec.selectable.get(i);
                    if (i > 0) sb.append(',');
                    sb.append("{\"type\":").append(sc.type)
                      .append(",\"name\":\"").append(jsonEscape(sc.name)).append("\"")
                      .append(",\"srMask\":").append(sc.srMask)
                      .append(",\"bitsMask\":").append(sc.bitsMask).append("}");
                }
            }
            sb.append("]\n");
            sb.append("  },\n");

            sb.append("  \"wiredHiFi\": {\n");
            sb.append("    \"hifiState\": ").append(probe != null && probe.wiredHiFiOn).append(",\n");
            sb.append("    \"policyHiRes\": ").append(baseline.policyHiRes).append(",\n");
            sb.append("    \"sampleRate\": ").append(probe != null ? probe.wiredSampleRate : 0).append(",\n");
            sb.append("    \"bits\": ").append(probe != null ? probe.wiredBits : 0).append(",\n");
            sb.append("    \"format\": \"").append(jsonEscape(probe != null ? probe.wiredFormat : "")).append("\"\n");
            sb.append("  },\n");

            // 绘制用的采样曲线（固定返回物理上扬 1012H 与物理下扬 1216 的净频响）
            boolean topIsCh0 = (dsp == null || !dsp.swapped);
            sb.append("  \"plotFreqs\": [");
            for (int i = 0; i < PLOT_FREQS.length; i++) {
                if (i > 0) sb.append(',');
                sb.append(Math.round(PLOT_FREQS[i]));
            }
            sb.append("],\n  \"curveTop\": [");
            for (int i = 0; i < PLOT_FREQS.length; i++) {
                if (i > 0) sb.append(',');
                sb.append(String.format(Locale.US, "%.2f", sampleNetDb(dsp, topIsCh0, PLOT_FREQS[i])));
            }
            sb.append("],\n  \"curveBot\": [");
            for (int i = 0; i < PLOT_FREQS.length; i++) {
                if (i > 0) sb.append(',');
                sb.append(String.format(Locale.US, "%.2f", sampleNetDb(dsp, !topIsCh0, PLOT_FREQS[i])));
            }
            sb.append("],\n");
            sb.append("  \"updatedAt\": ").append(System.currentTimeMillis()).append("\n");
            sb.append("}\n");

            File tmp = new File(STATUS_JSON + ".tmp");
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(sb.toString().getBytes(StandardCharsets.UTF_8));
            }
            tmp.setReadable(true, false);
            tmp.renameTo(new File(STATUS_JSON));
        } catch (Throwable ignored) {}
    }

    // -------------------------------------------------------------------------
    // 主事件循环
    // -------------------------------------------------------------------------
    public static void main(String[] args) {
        // 独立工具模式：以 system(1000) 身份推送或撤销带 miui.appIcon 杜比徽章的常驻状态通知
        if (args != null && args.length >= 3 && "--post-notif".equals(args[0])) {
            logToFile = false;
            quietStdout = true;
            String webuiTarget = args.length >= 4 ? args[3] : "";
            boolean ok = StatusNotifier.postNativeAsSystem(args[1], args[2], webuiTarget);
            System.out.println(ok ? "OK_NOTIF" : "ERR_NOTIF");
            if (!ok) System.exit(1);
            return;
        }
        if (args != null && args.length >= 1 && "--cancel-notif".equals(args[0])) {
            logToFile = false;
            quietStdout = true;
            StatusNotifier.cancelNativeAsSystem();
            System.out.println("OK_CANCEL");
            return;
        }
        if (args != null && args.length >= 2 && "--set-bt-codec".equals(args[0])) {
            logToFile = false;
            quietStdout = true;
            boolean ok = BtCodecProbe.setPreferenceAsSystem(args);
            if (!ok) System.exit(1);
            return;
        }

        // 独立工具模式：导出已安装可启动应用列表（不抢占 service.lock，不写 service.log）
        if (args != null && args.length > 0 && "--dump-apps".equals(args[0])) {
            logToFile = false;
            quietStdout = true;
            String outPath = (args.length >= 2 && args[1] != null && !args[1].isEmpty())
                    ? args[1] : APPS_CACHE_JSON;
            DeviceProbe p = new DeviceProbe();
            int count = dumpLaunchableAppsJson(p, outPath);
            if (count >= 0) {
                System.out.println("OK " + count);
            } else {
                System.out.println("ERR dump_apps");
                System.exit(1);
            }
            return;
        }

        if (!acquireLock()) {
            System.out.println("已存在运行中的实例，退出");
            return;
        }
        log("=== DynEqService " + VERSION + " 启动 (双引擎: 原生1.5ms时域IIR / 兼容FFT · 实测声学精校 · 虚拟低音 · 立体声拓宽 · 应用规则) pid="
                + android.os.Process.myPid() + " ===");

        final DeviceProbe probe = new DeviceProbe();
        probe.init();
        PaController pa = new PaController();
        BaselineInfo baseline = new BaselineInfo();
        baseline.refresh();
        final DolbyController dolby = new DolbyController();
        dolby.ensureInit();
        final BtCodecProbe btCodec = new BtCodecProbe();
        btCodec.checkLhdcMod();
        final StatusNotifier notifier = new StatusNotifier();
        final NativeBackend nativeFx = new NativeBackend();
        log("原生引擎探测: registered=" + nativeFx.isRegistered(true)
                + ", fused=" + new File(NATIVE_DISABLED_FLAG).exists());

        // 低优先级异步预热已安装应用列表缓存（仅当缺失或超过 24 小时）
        File cacheFile = new File(APPS_CACHE_JSON);
        if (!cacheFile.exists() || cacheFile.length() < 4
                || (System.currentTimeMillis() - cacheFile.lastModified() > APPS_CACHE_TTL_MS)) {
            Thread warmer = new Thread(() -> {
                try { Thread.sleep(5000L); } catch (Throwable ignored) {}
                int n = dumpLaunchableAppsJson(probe, APPS_CACHE_JSON);
                if (n >= 0) log("应用列表缓存已就绪 (" + n + " 个应用)");
            }, "spkeq-app-index");
            warmer.setDaemon(true);
            warmer.setPriority(Thread.MIN_PRIORITY);
            warmer.start();
        }

        DynamicsProcessing dp = null;
        ComputedDsp lastDsp = null;
        String lastArch = null;
        String lastFullSig = null;
        String activeEngine = "off";
        int lastRoute = Integer.MIN_VALUE;
        int lastVol = Integer.MIN_VALUE;
        int lastRot = Integer.MIN_VALUE;
        boolean lastActive = false;
        long lastStatusMs = 0;
        AppRule lastMatchedRule = null;
        long lastMatchMs = 0;
        String lastMatchLogKey = "";
        int savedAppVol = -1;
        String volOverridePkg = "";
        long lastPaTickMs = 0L;

        // 局部快通道缓存（杜比单独开关/情景切换时零重算、零触碰 EQ，毫秒级生效）
        EngineConfig lastCfg = null;
        EngineConfig lastEffCfg = null;
        AppRule lastActiveRule = null;
        String lastReason = "";
        String lastBypassReason = "";
        int lastAudioMode = AUDIO_MODE_NORMAL;
        boolean lastNativeAvail = false;
        boolean lastNativeFused = false;
        String lastRouteDeviceName = "";
        int lastMaxVol = 15;

        // 事件驱动即时唤醒：监听配置/命令/槽位文件变更，干掉 400ms 固定轮询死等（<3ms 响应）
        final Object wakeLock = new Object();
        final boolean[] wakeFlag = { false };
        final boolean[] dolbyFastWake = { false };
        final int obsMask = FileObserver.CLOSE_WRITE | FileObserver.MOVED_TO | FileObserver.CREATE | FileObserver.DELETE;
        FileObserver dirObserver = null;
        FileObserver slotObserver = null;
        try {
            new File(SLOTS_DIR).mkdirs();
            dirObserver = new FileObserver(DIR, obsMask) {
                @Override
                public void onEvent(int event, String path) {
                    if (path == null) return;
                    if ("status.json".equals(path) || "status.json.tmp".equals(path)
                            || "service.log".equals(path) || "native_mount.log".equals(path)
                            || "baseline.conf".equals(path) || path.endsWith(".tmp")) {
                        return;
                    }
                    synchronized (wakeLock) {
                        if ("dolby_cmd".equals(path)) dolbyFastWake[0] = true;
                        wakeFlag[0] = true;
                        wakeLock.notifyAll();
                    }
                }
            };
            dirObserver.startWatching();
            slotObserver = new FileObserver(SLOTS_DIR, obsMask) {
                @Override
                public void onEvent(int event, String path) {
                    if (path == null || path.endsWith(".tmp")) return;
                    synchronized (wakeLock) {
                        wakeFlag[0] = true;
                        wakeLock.notifyAll();
                    }
                }
            };
            slotObserver.startWatching();
            log("FileObserver 事件即时唤醒已就绪 (DIR + slots)");
        } catch (Throwable t) {
            log("FileObserver 不可用，回退轮询: " + t.getClass().getSimpleName());
        }
        final FileObserver dirObsRef = dirObserver;
        final FileObserver slotObsRef = slotObserver;

        // 退出时优雅恢复硬件 PA 寄存器与释放 effect
        final DynamicsProcessing[] dpRef = new DynamicsProcessing[1];
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            try { if (dirObsRef != null) dirObsRef.stopWatching(); } catch (Throwable ignored) {}
            try { if (slotObsRef != null) slotObsRef.stopWatching(); } catch (Throwable ignored) {}
            try { dolby.release(); } catch (Throwable ignored) {}
            try { nativeFx.release(); } catch (Throwable ignored) {}
            try { if (dpRef[0] != null) dpRef[0].release(); } catch (Throwable ignored) {}
            try { pa.revertToStock("shutdown"); } catch (Throwable ignored) {}
        }));

        while (true) {
            try {
                // 杜比独立局部快通道：仅 dolby_cmd 触发时直接下发杜比并刷新状态，零触碰 EQ/PA/路由
                boolean isFastDolby = false;
                synchronized (wakeLock) {
                    if (dolbyFastWake[0]) {
                        dolbyFastWake[0] = false;
                        isFastDolby = true;
                    }
                }
                if (isFastDolby && lastCfg != null && lastEffCfg != null && lastRoute != Integer.MIN_VALUE) {
                    if (dolby.processCommandFile()) {
                        writeStatusJson(lastCfg, lastEffCfg, lastActiveRule, lastDsp, pa, baseline, dolby, btCodec, probe,
                                lastActive, lastReason, lastBypassReason, lastAudioMode,
                                activeEngine, lastNativeAvail, lastNativeFused, lastRoute, lastRouteDeviceName, lastVol, lastMaxVol, lastRot);
                        notifier.update(lastCfg.notifyStatus, lastActive, lastReason, activeEngine, lastEffCfg, lastDsp, dolby,
                                btCodec, probe, lastCfg.hpEqOn, lastRoute, lastRouteDeviceName, lastVol, lastMaxVol, lastRot);
                        lastStatusMs = System.currentTimeMillis();
                        synchronized (wakeLock) {
                            if (!wakeFlag[0]) {
                                try { wakeLock.wait(400); } catch (Throwable ignored) {}
                            }
                            wakeFlag[0] = false;
                        }
                        continue;
                    }
                }

                long loopNow = System.currentTimeMillis();
                baseline.refresh();
                boolean dolbyChanged = dolby.processCommandFile() || dolby.poll(false);
                EngineConfig cfg = loadConfig();
                int audioMode = probe.audioMode();
                boolean inCallOrVoip = (audioMode == AUDIO_MODE_IN_CALL
                        || audioMode == AUDIO_MODE_IN_COMMUNICATION
                        || audioMode == AUDIO_MODE_RINGTONE);
                int rt = probe.routeType();
                boolean isSpeaker = (rt == TYPE_BUILTIN_SPEAKER
                        || rt == TYPE_BUILTIN_SPEAKER_SAFE
                        || rt == -1);
                boolean externalRoute = !isSpeaker;
                if (dolby.syncRouteScene(isSpeaker, routeName(rt), cfg.dolbySceneAuto)) {
                    dolbyChanged = true;
                }
                boolean isBtRoute = (rt == 8 || rt == 26 || rt == 27); // A2DP / BLE_HEADSET / BLE_SPEAKER
                boolean btCodecChanged = btCodec.poll(isBtRoute, rt != lastRoute);
                boolean wiredHiFiChanged = probe.syncWiredHiFi(rt, inCallOrVoip, rt != lastRoute);
                String routeDeviceName = probe.resolveDeviceName(rt, btCodec, cfg.wiredName, baseline.isXaga);
                boolean hpPeqActive = externalRoute && cfg.hpEqOn;
                boolean routeOk = !cfg.forceOff && (isSpeaker || cfg.allDevices || hpPeqActive);
                if (!cfg.forceOff && rt != lastRoute) {
                    log("路由变化 -> " + routeName(rt) + "(" + rt + ") [" + routeDeviceName + "] "
                            + (routeOk ? (externalRoute ? "耳机/外接纯净模式（已跳过扬声器校准）" : "生效") : "旁路"));
                    lastRoute = rt;
                }

                // 应用专属音效匹配（未启用或无规则时零开销；3 秒切歌保持防闪烁；删改规则立即生效；蓝牙场景亦支持联动低延迟/高音质）
                AppRule activeRule = null;
                if (cfg.appAuto && !cfg.forceOff && (routeOk || isBtRoute)) {
                    Map<String, AppRule> rules = loadAppRules();
                    if (!rules.isEmpty()) {
                        AppRule hit = probe.findActiveMatchedRule(rules);
                        if (hit != null) {
                            lastMatchedRule = hit;
                            lastMatchMs = loopNow;
                        } else if (lastMatchedRule != null) {
                            AppRule fresh = rules.get(lastMatchedRule.pkg);
                            if (fresh == null || (loopNow - lastMatchMs > APP_HOLDOVER_MS)) {
                                lastMatchedRule = null;
                            } else {
                                lastMatchedRule = fresh;
                            }
                        }
                        if (lastMatchedRule != null) {
                            // 若规则指向已删除的自定义槽位文件，安全回退全局默认预设
                            if (isValidSlotPreset(lastMatchedRule.target)
                                    && !new File(resolveCustomEqPath(lastMatchedRule.target)).exists()) {
                                activeRule = null;
                            } else {
                                activeRule = lastMatchedRule;
                            }
                        }
                    } else {
                        lastMatchedRule = null;
                    }
                } else {
                    lastMatchedRule = null;
                }

                String matchKey = (activeRule == null) ? ""
                        : (activeRule.pkg + "->" + activeRule.target + "@" + activeRule.frameMs
                           + "#v" + activeRule.volPct + "#m" + activeRule.mbcMode + "#b" + activeRule.btMode);
                btCodec.autoManage(isBtRoute, cfg, activeRule);
                if (!matchKey.equals(lastMatchLogKey)) {
                    if (activeRule != null) {
                        log("APP匹配 " + activeRule.label + " (" + activeRule.pkg + ") -> "
                                + activeRule.target
                                + (activeRule.frameMs > 0 ? (" [" + activeRule.frameMs + "ms]") : "")
                                + (activeRule.volPct >= 0 ? (" [vol=" + activeRule.volPct + "%]") : "")
                                + (!activeRule.mbcMode.isEmpty() ? (" [mbc=" + activeRule.mbcMode + "]") : ""));
                    } else if (!lastMatchLogKey.isEmpty()) {
                        log("APP恢复默认 -> " + cfg.preset);
                    }
                    lastMatchLogKey = matchKey;
                }

                int vol = probe.musicVolume();
                int maxVol = probe.musicMaxVolume();

                // 应用专属目标音量覆盖（严格仅在内置扬声器生效，防止插耳机被外放音量吓耳）
                if (activeRule != null && activeRule.volPct >= 0 && routeOk && isSpeaker) {
                    if (!activeRule.pkg.equals(volOverridePkg)) {
                        if (savedAppVol < 0) savedAppVol = vol;
                        int targetIdx = clampInt(Math.round(activeRule.volPct * maxVol / 100f), 0, maxVol);
                        probe.setMusicVolume(targetIdx);
                        vol = targetIdx;
                        volOverridePkg = activeRule.pkg;
                        log("APP音量 " + activeRule.label + " -> " + activeRule.volPct + "% (" + targetIdx + "/" + maxVol + ")");
                    }
                } else if (!volOverridePkg.isEmpty()) {
                    if (routeOk && isSpeaker && savedAppVol >= 0) {
                        probe.setMusicVolume(savedAppVol);
                        vol = savedAppVol;
                        log("APP音量恢复 -> " + savedAppVol + "/" + maxVol);
                    }
                    savedAppVol = -1;
                    volOverridePkg = "";
                }

                boolean appBypass = (activeRule != null && "bypass".equals(activeRule.target));
                EngineConfig effCfg = (activeRule != null && !appBypass)
                        ? cfg.deriveWith(activeRule.target, activeRule.frameMs, activeRule.mbcMode)
                        : cfg;
                if (externalRoute) {
                    effCfg = cfg.hpEqOn ? effCfg.deriveForHeadphonePeq() : effCfg.deriveForExternal();
                }

                boolean needRot = !externalRoute && (effCfg.asym || Math.abs(effCfg.balPort) > 0.01f
                        || Math.abs(effCfg.balLand) > 0.01f || effCfg.width > 0 || cfg.notifyStatus);
                int rot = needRot ? probe.rotation() : 0;

                boolean customEmptyOrZero = isCustomEmptyOrZero(effCfg);
                boolean wantActive = routeOk && !inCallOrVoip && !appBypass && !customEmptyOrZero;
                String reason = cfg.forceOff ? "MASTER_OFF"
                        : (inCallOrVoip ? "CALL_MODE"
                        : (!routeOk ? "ROUTE_OFF"
                        : (appBypass ? "APP_BYPASS"
                        : (customEmptyOrZero ? "ALL_ZERO" : "APPLY"))));
                String bypassReason = cfg.forceOff ? "master_off"
                        : (inCallOrVoip ? "call_mode"
                        : (!routeOk ? "route_off"
                        : (appBypass ? "app_bypass"
                        : (customEmptyOrZero ? "all_zero" : ""))));

                ComputedDsp dsp = computeDsp(effCfg, vol, maxVol, rot, externalRoute);
                boolean nativeFused = new File(NATIVE_DISABLED_FLAG).exists();
                boolean wantNative = wantActive && nativeFx.canAttempt(effCfg, dsp);
                boolean nativeAvail = !nativeFused && nativeFx.isRegistered(false);

                // audioserver 重启 / effect 失效自愈探测
                boolean needRecover = false;
                if (wantActive) {
                    if (nativeFx.effect != null) {
                        if (!nativeFx.isHealthy()) {
                            needRecover = true;
                            nativeFx.recordFailure("lost_control");
                            wantNative = nativeFx.canAttempt(effCfg, dsp);
                        }
                    } else if (dp != null) {
                        try {
                            if (!dp.getEnabled() || !dp.hasControl()) needRecover = true;
                        } catch (Throwable t) {
                            needRecover = true;
                        }
                    } else {
                        needRecover = true;
                    }
                    if (wantNative && nativeFx.effect == null) needRecover = true;
                    if (!wantNative && nativeFx.effect != null) needRecover = true;
                }

                int sigVol = (effCfg.volAdapt || effCfg.vbass > 0) ? vol : -1;
                int sigRot = needRot ? (rot & 3) : 0;
                String effSig = effCfg.signature();
                String fullSig = effSig + "|gp=" + cfg.preset + "|app=" + matchKey
                        + "|ext=" + (externalRoute ? 1 : 0)
                        + "|act=" + (wantActive ? 1 : 0) + "|nat=" + (wantNative ? 1 : 0)
                        + "|v=" + sigVol + "|r=" + sigRot + "|rsn=" + reason;

                boolean stateChanged = !fullSig.equals(lastFullSig) || needRecover;

                if (stateChanged) {
                    if (!wantActive) {
                        nativeFx.release();
                        if (dp != null) {
                            try { dp.release(); } catch (Throwable ignored) {}
                            dp = null;
                            dpRef[0] = null;
                            lastDsp = null;
                            lastArch = null;
                        }
                        activeEngine = "off";
                        if (lastActive || lastFullSig == null) {
                            log(cfg.forceOff
                                    ? "BYPASS (总开关已关闭模块，已卸载 effect)"
                                    : (inCallOrVoip ? "BYPASS (通话/VoIP/响铃模式 audioMode=" + audioMode + "，已卸载 effect)"
                                    : (!routeOk ? "BYPASS (非扬声器输出，已卸载 effect)"
                                    : (appBypass ? "BYPASS (应用专属原厂直出: " + activeRule.label + "，已卸载 effect)"
                                                 : "BYPASS (自定义曲线为空或全零)"))));
                        }
                    } else {
                        boolean handledNative = false;
                        if (wantNative) {
                            if (dp != null) {
                                try { dp.release(); } catch (Throwable ignored) {}
                                dp = null;
                                dpRef[0] = null;
                                lastArch = null;
                            }
                            if (nativeFx.effect == null) {
                                if (nativeFx.attach(effCfg, dsp)) {
                                    handledNative = true;
                                    activeEngine = "native_iir";
                                    lastDsp = dsp;
                                    log(String.format(Locale.US,
                                            "APPLY[native_iir] preset=%s drive=%d vbass=%d%% width=%d%%(%s) mbc=%s asym=%d bal=%.1f/%.1f hpf=%.0fHz in=%+.1f/%+.1fdB lim=%.1fdB (1.5ms)",
                                            effCfg.preset, effCfg.drive, effCfg.vbass, effCfg.width,
                                            dsp.isLandscape ? "land" : "port",
                                            dsp.mbcEnabled ? effCfg.mbcMode : "off",
                                            effCfg.asym ? 1 : 0, effCfg.balPort, effCfg.balLand,
                                            dsp.effectiveHpfHz, dsp.inputGainDbCh0, dsp.inputGainDbCh1, dsp.limThresholdDb));
                                }
                            } else if (nativeFx.update(effCfg, dsp)) {
                                handledNative = true;
                                activeEngine = "native_iir";
                                lastDsp = dsp;
                                String prevEff = (lastFullSig != null && lastFullSig.contains("|gp="))
                                        ? lastFullSig.substring(0, lastFullSig.indexOf("|gp=")) : "";
                                if (!(vol != lastVol && rot == lastRot && effSig.equals(prevEff))) {
                                    log(String.format(Locale.US,
                                            "UPDATE[native_iir] seq=%d preset=%s vbass=%d%% width=%d%%(%s) mbc=%s bal=%.1f/%.1f rot=%d°",
                                            nativeFx.seq, effCfg.preset, effCfg.vbass, effCfg.width,
                                            dsp.isLandscape ? "land" : "port",
                                            dsp.mbcEnabled ? effCfg.mbcMode : "off",
                                            effCfg.balPort, effCfg.balLand, rot * 90));
                                }
                            } else {
                                nativeFx.release();
                            }
                        } else if (nativeFx.effect != null) {
                            nativeFx.release();
                        }

                        if (!handledNative) {
                            String arch = dsp.archKey();
                            boolean structuralChange = (dp == null) || needRecover || !arch.equals(lastArch);
                            if (structuralChange) {
                                if (needRecover && dp != null) log("检测到 audioserver 重建/effect 失控，自动重建恢复");
                                if (dp != null) {
                                    try { dp.release(); } catch (Throwable ignored) {}
                                    dp = null;
                                    dpRef[0] = null;
                                }
                                dp = buildEffect(dsp);
                                dp.setEnabled(true);
                                dpRef[0] = dp;
                                lastDsp = dsp;
                                lastArch = arch;
                                activeEngine = "compat_fft";
                                AudioEffect.Descriptor desc = dp.getDescriptor();
                                log(String.format(Locale.US,
                                        "APPLY[compat_fft] preset=%s drive=%d mbc=%s(%d段) adapt=%d asym=%d bal=%.1f/%.1f hpf=%.0fHz frame=%dms(%d段) in=%+.1f/%+.1fdB lim=%.1fdB (%s)",
                                        effCfg.preset, effCfg.drive,
                                        dsp.mbcEnabled ? effCfg.mbcMode : "off", dsp.mbcBands.size(),
                                        effCfg.volAdapt ? 1 : 0, effCfg.asym ? 1 : 0, effCfg.balPort, effCfg.balLand,
                                        dsp.effectiveHpfHz, dsp.frameMs, dsp.bandCount,
                                        dsp.inputGainDbCh0, dsp.inputGainDbCh1, dsp.limThresholdDb, desc.name));
                            } else {
                                try {
                                    updateEffectInPlace(dp, lastDsp, dsp);
                                    lastDsp = dsp;
                                    activeEngine = "compat_fft";
                                    String prevEff = (lastFullSig != null && lastFullSig.contains("|gp="))
                                            ? lastFullSig.substring(0, lastFullSig.indexOf("|gp=")) : "";
                                    if (!(vol != lastVol && rot == lastRot && effSig.equals(prevEff))) {
                                        log(String.format(Locale.US,
                                                "UPDATE[compat_fft] preset=%s drive=%d mbc=%s bal=%.1f/%.1f vol=%d/%d rot=%d°",
                                                effCfg.preset, effCfg.drive,
                                                dsp.mbcEnabled ? effCfg.mbcMode : "off",
                                                effCfg.balPort, effCfg.balLand, vol, maxVol, rot * 90));
                                    }
                                } catch (Throwable t) {
                                    log("热更新异常，降级重建: " + t.getClass().getSimpleName());
                                    try { dp.release(); } catch (Throwable ignored) {}
                                    dp = buildEffect(dsp);
                                    dp.setEnabled(true);
                                    dpRef[0] = dp;
                                    lastDsp = dsp;
                                    lastArch = arch;
                                    activeEngine = "compat_fft";
                                }
                            }
                        }
                    }
                    lastFullSig = fullSig;
                    lastActive = wantActive;
                    lastVol = vol;
                    lastRot = rot;
                }

                // 硬件 PA 推力与看门狗维护（节流 2s，避免阻塞快速调参响应；pa_drive==0 时完全只读）
                long now = System.currentTimeMillis();
                if (stateChanged || now - lastPaTickMs >= 2000L) {
                    pa.tick(cfg.paDrive, wantActive && isSpeaker, stateChanged);
                    lastPaTickMs = now;
                }

                boolean devNameChanged = !routeDeviceName.equals(lastRouteDeviceName);
                lastCfg = cfg;
                lastEffCfg = effCfg;
                lastActiveRule = activeRule;
                lastReason = reason;
                lastBypassReason = bypassReason;
                lastAudioMode = audioMode;
                lastNativeAvail = nativeAvail;
                lastNativeFused = nativeFused;
                lastRouteDeviceName = routeDeviceName;
                lastMaxVol = maxVol;

                // 定期刷新遥测 JSON 与通知栏状态（状态变化立写，或每 2 秒更新电量/音量/PA/杜比读数）
                if (stateChanged || dolbyChanged || btCodecChanged || wiredHiFiChanged || devNameChanged || vol != lastVol || rot != lastRot || now - lastStatusMs >= 2000) {
                    writeStatusJson(cfg, effCfg, activeRule, dsp, pa, baseline, dolby, btCodec, probe, wantActive, reason, bypassReason, audioMode,
                            activeEngine, nativeAvail, nativeFused, rt, routeDeviceName, vol, maxVol, rot);
                    notifier.update(cfg.notifyStatus, wantActive, reason, activeEngine, effCfg, dsp, dolby, btCodec, probe, cfg.hpEqOn, rt, routeDeviceName, vol, maxVol, rot);
                    lastStatusMs = now;
                    lastVol = vol;
                    lastRot = rot;
                }
            } catch (Throwable t) {
                log("loop error: " + t.getClass().getSimpleName() + ": " + t.getMessage());
            }
            synchronized (wakeLock) {
                if (!wakeFlag[0]) {
                    try { wakeLock.wait(400); } catch (Throwable ignored) {}
                }
                wakeFlag[0] = false;
            }
        }
    }
}
