#pragma once
#include "spkeq_params.h"
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstring>

namespace spkeq {

static constexpr double kPi = 3.14159265358979323846;
static constexpr double kInvSqrt2 = 0.70710678118654752440;
static constexpr int kMaxLookahead = 640; // >= 1.6 ms at 384 kHz

static inline double flushDenorm(double x) {
    return (std::fabs(x) < 1e-24) ? 0.0 : x;
}

static inline double dbToLin(double db) {
    return std::pow(10.0, db * 0.05);
}

static inline double linToDb(double lin) {
    return 20.0 * std::log10(lin > 1e-12 ? lin : 1e-12);
}

static inline float clampf(float v, float lo, float hi) {
    return v < lo ? lo : (v > hi ? hi : v);
}

static inline double clampd(double v, double lo, double hi) {
    return v < lo ? lo : (v > hi ? hi : v);
}

// Double-precision Transposed Direct Form II biquad
struct Biquad {
    double b0 = 1.0, b1 = 0.0, b2 = 0.0;
    double a1 = 0.0, a2 = 0.0;
    double s1 = 0.0, s2 = 0.0;

    void reset() { s1 = 0.0; s2 = 0.0; }

    void setIdentity() {
        b0 = 1.0; b1 = 0.0; b2 = 0.0;
        a1 = 0.0; a2 = 0.0;
    }

    inline double process(double x) {
        double y = b0 * x + s1;
        s1 = flushDenorm(b1 * x - a1 * y + s2);
        s2 = flushDenorm(b2 * x - a2 * y);
        return y;
    }

    void normalize(double nb0, double nb1, double nb2, double na0, double na1, double na2) {
        if (std::fabs(na0) < 1e-18) { setIdentity(); return; }
        double inv = 1.0 / na0;
        b0 = nb0 * inv; b1 = nb1 * inv; b2 = nb2 * inv;
        a1 = na1 * inv; a2 = na2 * inv;
    }

    void setPeaking(double fs, double fc, double gainDb, double q) {
        if (std::fabs(gainDb) < 0.005) { setIdentity(); return; }
        fc = clampd(fc, 10.0, fs * 0.465);
        q = clampd(q, 0.25, 16.0);
        double A = std::pow(10.0, clampd(gainDb, -24.0, 18.0) / 40.0);
        double w0 = 2.0 * kPi * fc / fs;
        double cw = std::cos(w0);
        double alpha = std::sin(w0) / (2.0 * q);
        normalize(1.0 + alpha * A, -2.0 * cw, 1.0 - alpha * A,
                  1.0 + alpha / A, -2.0 * cw, 1.0 - alpha / A);
    }

    void setLowShelf(double fs, double fc, double gainDb, double qOrS, bool isSlope) {
        if (std::fabs(gainDb) < 0.005) { setIdentity(); return; }
        fc = clampd(fc, 10.0, fs * 0.465);
        double A = std::pow(10.0, clampd(gainDb, -24.0, 18.0) / 40.0);
        double w0 = 2.0 * kPi * fc / fs;
        double cw = std::cos(w0), sw = std::sin(w0);
        double alpha;
        if (isSlope) {
            double S = clampd(qOrS, 0.25, 2.5);
            double inner = (A + 1.0 / A) * (1.0 / S - 1.0) + 2.0;
            alpha = (sw * 0.5) * std::sqrt(inner > 0.01 ? inner : 0.01);
        } else {
            alpha = sw / (2.0 * clampd(qOrS, 0.30, 4.0));
        }
        double twoSqrtAAlpha = 2.0 * std::sqrt(A) * alpha;
        normalize(A * ((A + 1.0) - (A - 1.0) * cw + twoSqrtAAlpha),
                  2.0 * A * ((A - 1.0) - (A + 1.0) * cw),
                  A * ((A + 1.0) - (A - 1.0) * cw - twoSqrtAAlpha),
                  (A + 1.0) + (A - 1.0) * cw + twoSqrtAAlpha,
                  -2.0 * ((A - 1.0) + (A + 1.0) * cw),
                  (A + 1.0) + (A - 1.0) * cw - twoSqrtAAlpha);
    }

    void setHighShelf(double fs, double fc, double gainDb, double qOrS, bool isSlope) {
        if (std::fabs(gainDb) < 0.005) { setIdentity(); return; }
        fc = clampd(fc, 10.0, fs * 0.465);
        double A = std::pow(10.0, clampd(gainDb, -24.0, 18.0) / 40.0);
        double w0 = 2.0 * kPi * fc / fs;
        double cw = std::cos(w0), sw = std::sin(w0);
        double alpha;
        if (isSlope) {
            double S = clampd(qOrS, 0.25, 2.5);
            double inner = (A + 1.0 / A) * (1.0 / S - 1.0) + 2.0;
            alpha = (sw * 0.5) * std::sqrt(inner > 0.01 ? inner : 0.01);
        } else {
            alpha = sw / (2.0 * clampd(qOrS, 0.30, 4.0));
        }
        double twoSqrtAAlpha = 2.0 * std::sqrt(A) * alpha;
        normalize(A * ((A + 1.0) + (A - 1.0) * cw + twoSqrtAAlpha),
                  -2.0 * A * ((A - 1.0) + (A + 1.0) * cw),
                  A * ((A + 1.0) + (A - 1.0) * cw - twoSqrtAAlpha),
                  (A + 1.0) - (A - 1.0) * cw + twoSqrtAAlpha,
                  2.0 * ((A - 1.0) - (A + 1.0) * cw),
                  (A + 1.0) - (A - 1.0) * cw - twoSqrtAAlpha);
    }

    void setLowPass(double fs, double fc, double q = kInvSqrt2) {
        fc = clampd(fc, 10.0, fs * 0.47);
        double w0 = 2.0 * kPi * fc / fs;
        double cw = std::cos(w0);
        double alpha = std::sin(w0) / (2.0 * q);
        normalize((1.0 - cw) * 0.5, 1.0 - cw, (1.0 - cw) * 0.5,
                  1.0 + alpha, -2.0 * cw, 1.0 - alpha);
    }

    void setHighPass(double fs, double fc, double q = kInvSqrt2) {
        fc = clampd(fc, 10.0, fs * 0.47);
        double w0 = 2.0 * kPi * fc / fs;
        double cw = std::cos(w0);
        double alpha = std::sin(w0) / (2.0 * q);
        normalize((1.0 + cw) * 0.5, -(1.0 + cw), (1.0 + cw) * 0.5,
                  1.0 + alpha, -2.0 * cw, 1.0 - alpha);
    }

    void setAllPassLR4(double fs, double fc) {
        fc = clampd(fc, 10.0, fs * 0.47);
        double w0 = 2.0 * kPi * fc / fs;
        double cw = std::cos(w0);
        double alpha = std::sin(w0) / (2.0 * kInvSqrt2);
        normalize(1.0 - alpha, -2.0 * cw, 1.0 + alpha,
                  1.0 + alpha, -2.0 * cw, 1.0 - alpha);
    }

    void setFromSpec(double fs, const SpkEqBiquadSpec& s) {
        switch (s.type) {
            case SPKEQ_FILT_LS:       setLowShelf(fs, s.freq, s.gainDb, s.q, false); break;
            case SPKEQ_FILT_HS:       setHighShelf(fs, s.freq, s.gainDb, s.q, false); break;
            case SPKEQ_FILT_HP2:      setHighPass(fs, s.freq, kInvSqrt2); break;
            case SPKEQ_FILT_LP2:      setLowPass(fs, s.freq, kInvSqrt2); break;
            case SPKEQ_FILT_LS_SLOPE: setLowShelf(fs, s.freq, s.gainDb, s.q, true); break;
            case SPKEQ_FILT_HS_SLOPE: setHighShelf(fs, s.freq, s.gainDb, s.q, true); break;
            case SPKEQ_FILT_PK:
            default:                  setPeaking(fs, s.freq, s.gainDb, s.q); break;
        }
    }
};

struct LR4Pair {
    Biquad lp1, lp2, hp1, hp2;
    void configure(double fs, double fc) {
        lp1.setLowPass(fs, fc, kInvSqrt2); lp2.setLowPass(fs, fc, kInvSqrt2);
        hp1.setHighPass(fs, fc, kInvSqrt2); hp2.setHighPass(fs, fc, kInvSqrt2);
    }
    void reset() { lp1.reset(); lp2.reset(); hp1.reset(); hp2.reset(); }
    inline void split(double x, double& lo, double& hi) {
        lo = lp2.process(lp1.process(x));
        hi = hp2.process(hp1.process(x));
    }
};

struct EqBank {
    static constexpr int kMaxSections = SPKEQ_MAX_BIQUADS + 2;
    int countL = 0, countR = 0;
    Biquad secL[kMaxSections], secR[kMaxSections];

    void reset() {
        for (int i = 0; i < countL; ++i) secL[i].reset();
        for (int i = 0; i < countR; ++i) secR[i].reset();
    }

    void build(double fs, const SpkEqParamBlock& p) {
        static constexpr double kBw4Q1 = 0.541196100146197;
        static constexpr double kBw4Q2 = 1.3065629648763766;
        countL = 0;
        if (p.hpfHzL > 5.0f) {
            secL[countL++].setHighPass(fs, p.hpfHzL, kBw4Q1);
            secL[countL++].setHighPass(fs, p.hpfHzL, kBw4Q2);
        }
        uint32_t nL = std::min(p.eqCountL, SPKEQ_MAX_BIQUADS);
        for (uint32_t i = 0; i < nL; ++i) {
            const auto& sp = p.eqL[i];
            if ((sp.type == SPKEQ_FILT_PK || sp.type == SPKEQ_FILT_LS || sp.type == SPKEQ_FILT_HS
                 || sp.type == SPKEQ_FILT_LS_SLOPE || sp.type == SPKEQ_FILT_HS_SLOPE)
                && std::fabs(sp.gainDb) < 0.005f) continue;
            secL[countL++].setFromSpec(fs, sp);
        }

        countR = 0;
        if (p.hpfHzR > 5.0f) {
            secR[countR++].setHighPass(fs, p.hpfHzR, kBw4Q1);
            secR[countR++].setHighPass(fs, p.hpfHzR, kBw4Q2);
        }
        uint32_t nR = std::min(p.eqCountR, SPKEQ_MAX_BIQUADS);
        for (uint32_t i = 0; i < nR; ++i) {
            const auto& sp = p.eqR[i];
            if ((sp.type == SPKEQ_FILT_PK || sp.type == SPKEQ_FILT_LS || sp.type == SPKEQ_FILT_HS
                 || sp.type == SPKEQ_FILT_LS_SLOPE || sp.type == SPKEQ_FILT_HS_SLOPE)
                && std::fabs(sp.gainDb) < 0.005f) continue;
            secR[countR++].setFromSpec(fs, sp);
        }
    }

    inline void process(double& l, double& r) {
        double xl = l;
        for (int i = 0; i < countL; ++i) xl = secL[i].process(xl);
        double xr = r;
        for (int i = 0; i < countR; ++i) xr = secR[i].process(xr);
        l = xl; r = xr;
    }
};

// xaga-customized Psychoacoustic Missing-Fundamental Virtual Bass:
// Tailored for 1216 bottom woofer (strong 130-340Hz) + Dolby DAP virtual-bass-mode=3 synergy.
// Harvests 42-145 Hz sub/kick, synthesizes clean 2nd+3rd harmonics strictly band-limited to
// 135-340 Hz (staying below Dolby's 500-780 Hz mix ceiling), and routes asymmetrically via
// vbassWeightL/R (1216 gets 1.0, 1012H earpiece gets 0.25 to avoid small-driver buzz).
struct VirtualBass {
    Biquad extHp1, extHp2, extLp1, extLp2;
    Biquad outHp1, outHp2, outLp1, outLp2;
    double dcX1 = 0.0, dcY1 = 0.0, dcCoef = 0.996;
    double env = 0.0, attCoef = 0.0, relCoef = 0.0;

    void init(double fs) {
        extHp1.setHighPass(fs, 42.0, kInvSqrt2);
        extHp2.setHighPass(fs, 42.0, kInvSqrt2);
        extLp1.setLowPass(fs, 145.0, kInvSqrt2);
        extLp2.setLowPass(fs, 145.0, kInvSqrt2);
        outHp1.setHighPass(fs, 135.0, kInvSqrt2);
        outHp2.setHighPass(fs, 135.0, kInvSqrt2);
        outLp1.setLowPass(fs, 340.0, kInvSqrt2);
        outLp2.setLowPass(fs, 340.0, kInvSqrt2);
        dcCoef = std::exp(-2.0 * kPi * 30.0 / fs);
        attCoef = std::exp(-1.0 / (0.0025 * fs));
        relCoef = std::exp(-1.0 / (0.055 * fs));
        reset();
    }

    void reset() {
        extHp1.reset(); extHp2.reset(); extLp1.reset(); extLp2.reset();
        outHp1.reset(); outHp2.reset(); outLp1.reset(); outLp2.reset();
        dcX1 = 0.0; dcY1 = 0.0; env = 0.0;
    }

    inline double processMono(double mono) {
        double sub = extLp2.process(extLp1.process(extHp2.process(extHp1.process(mono))));
        double a = std::fabs(sub);
        double c = (a > env) ? attCoef : relCoef;
        env = flushDenorm(a + c * (env - a));

        static constexpr double kGateLo = 0.0015848932; // -56 dBFS
        static constexpr double kGateHi = 0.0079432823; // -42 dBFS
        if (env <= kGateLo) {
            return outLp2.process(outLp1.process(outHp2.process(outHp1.process(0.0))));
        }
        double gate = clampd((env - kGateLo) / (kGateHi - kGateLo), 0.0, 1.0);
        gate = gate * gate;

        double u = clampd(sub / (env + 1e-6), -2.2, 2.2);
        // Clean octave (2nd) + gentle 3rd harmonic tuned to complement Dolby DAP virtual-bass-mode=3
        double h2 = u * u * 1.10;
        double h3 = (4.0 * u * u * u - 3.0 * u) * 0.36;
        double raw = std::tanh(h2 + h3) * env * gate;

        double hp = raw - dcX1 + dcCoef * dcY1;
        dcX1 = raw;
        dcY1 = flushDenorm(hp);

        double shaped = outLp2.process(outLp1.process(outHp2.process(outHp1.process(hp))));
        static constexpr double kCap = 0.28;
        return kCap * std::tanh(shaped / kCap);
    }
};

// xaga-customized RACE / XTC Stereo Widener:
// Redmi Note 11T Pro speaker span ~15.8 cm -> 0.198 ms contralateral ITD at ~35 cm.
// Low crossover raised to 420 Hz so 1012H earpiece isn't loaded with extra low-mid Side energy.
struct StereoWidener {
    static constexpr int kMaxXtcDelay = 128;
    LR4Pair xoLoL, xoLoR, xoHiL, xoHiR;
    Biquad apLoL, apLoR;
    double hpCoef = 0.962, lpCoef = 0.46;
    double hpX1 = 0.0, hpY1 = 0.0, lpY1 = 0.0;
    double sideDelay[kMaxXtcDelay] = {};
    int delaySamp = 10; // ~0.198 ms at 48 kHz
    int dPos = 0;
    double midE = 1e-8, sideE = 1e-8, meterCoef = 0.999;

    void init(double fs) {
        xoLoL.configure(fs, 420.0);
        xoLoR.configure(fs, 420.0);
        xoHiL.configure(fs, 6200.0);
        xoHiR.configure(fs, 6200.0);
        apLoL.setAllPassLR4(fs, 6200.0);
        apLoR.setAllPassLR4(fs, 6200.0);
        hpCoef = std::exp(-2.0 * kPi * 320.0 / fs);
        lpCoef = 1.0 - std::exp(-2.0 * kPi * 4800.0 / fs);
        delaySamp = std::max(2, std::min(kMaxXtcDelay - 2, (int)std::llround(0.000198 * fs)));
        meterCoef = std::exp(-1.0 / (0.045 * fs));
        reset();
    }

    void reset() {
        xoLoL.reset(); xoLoR.reset(); xoHiL.reset(); xoHiR.reset();
        apLoL.reset(); apLoR.reset();
        hpX1 = 0.0; hpY1 = 0.0; lpY1 = 0.0;
        std::memset(sideDelay, 0, sizeof(sideDelay));
        dPos = 0; midE = 1e-8; sideE = 1e-8;
    }

    inline void process(double& l, double& r, double w) {
        double loL, hi1L, midL, hiL;
        double loR, hi1R, midR, hiR;
        xoLoL.split(l, loL, hi1L);
        xoLoR.split(r, loR, hi1R);
        xoHiL.split(hi1L, midL, hiL);
        xoHiR.split(hi1R, midR, hiR);
        loL = apLoL.process(loL);
        loR = apLoR.process(loR);

        // Below 420 Hz: preserve natural 1216 bass foundation without widening into 1012H
        double loM = (loL + loR) * 0.5;
        double loS = (loL - loR) * 0.5 * (1.0 - 0.10 * w);

        // 420-6200 Hz: RACE XTC strictly on Side (keeps center vocal/dialogue pure)
        double midM = (midL + midR) * 0.5;
        double midS = (midL - midR) * 0.5;
        int rPos = (dPos - delaySamp + kMaxXtcDelay) % kMaxXtcDelay;
        double dSig = sideDelay[rPos];
        double hp = dSig - hpX1 + hpCoef * hpY1;
        hpX1 = dSig; hpY1 = flushDenorm(hp);
        lpY1 = flushDenorm(lpY1 + lpCoef * (hp - lpY1));
        double fb = lpY1;
        double alpha = 0.54 * w; // gentler feedback when chained after Dolby DAP virtualizer
        double sDrive = 1.0 + 0.85 * w;
        double xtcS = flushDenorm(midS * sDrive * (1.0 - 0.25 * alpha) + alpha * fb);
        double softS = 0.76 * std::tanh(xtcS / 0.76);
        sideDelay[dPos] = softS;
        dPos = (dPos + 1) % kMaxXtcDelay;

        midE = flushDenorm(midM * midM + meterCoef * (midE - midM * midM));
        sideE = flushDenorm(softS * softS + meterCoef * (sideE - softS * softS));
        double sideRatio = sideE / (midE + sideE + 1e-12);
        double mGain = 1.0 - 0.20 * w * sideRatio;
        midM *= mGain;

        double hiM = (hiL + hiR) * 0.5;
        double hiS = (hiL - hiR) * 0.5 * (1.0 + 0.48 * w);

        l = (loM + loS) + (midM + softS) + (hiM + hiS);
        r = (loM - loS) + (midM - softS) + (hiM - hiS);
    }
};

// Phase-coherent allpass-matched LR4 multiband soft-knee stereo-linked compressor (1..5 bands)
struct MultibandComp {
    int numBands = 0;
    float cutoffs[SPKEQ_MAX_MBC] = {};
    LR4Pair xoL[SPKEQ_MAX_MBC - 1], xoR[SPKEQ_MAX_MBC - 1];
    Biquad apL[SPKEQ_MAX_MBC - 2][SPKEQ_MAX_MBC - 1];
    Biquad apR[SPKEQ_MAX_MBC - 2][SPKEQ_MAX_MBC - 1];

    struct BandState {
        double thrDb = -20.0, ratio = 2.0, kneeDb = 8.0;
        double preLin = 1.0, postLin = 1.0;
        double attCoef = 0.99, relCoef = 0.999, env = 0.0;
    } band[SPKEQ_MAX_MBC];

    void resetStates() {
        for (uint32_t i = 0; i < SPKEQ_MAX_MBC - 1; ++i) { xoL[i].reset(); xoR[i].reset(); }
        for (uint32_t i = 0; i < SPKEQ_MAX_MBC - 2; ++i)
            for (uint32_t j = 0; j < SPKEQ_MAX_MBC - 1; ++j) { apL[i][j].reset(); apR[i][j].reset(); }
        for (uint32_t i = 0; i < SPKEQ_MAX_MBC; ++i) band[i].env = 0.0;
    }

    void configure(double fs, const SpkEqMbcSpec* specs, int count) {
        count = std::max(0, std::min(count, (int)SPKEQ_MAX_MBC));
        bool topoChanged = (count != numBands);
        for (int i = 0; i < count - 1 && !topoChanged; ++i) {
            if (std::fabs(cutoffs[i] - specs[i].cutoffHz) > 1.0f) topoChanged = true;
        }
        numBands = count;
        if (topoChanged) {
            for (int i = 0; i < count - 1; ++i) {
                float fc = clampf(specs[i].cutoffHz, 40.0f, (float)(fs * 0.44));
                if (i > 0 && fc <= cutoffs[i - 1] + 20.0f) fc = cutoffs[i - 1] + 20.0f;
                cutoffs[i] = fc;
                xoL[i].configure(fs, fc);
                xoR[i].configure(fs, fc);
            }
            for (int b = 0; b < count - 2; ++b) {
                for (int j = b + 1; j < count - 1; ++j) {
                    apL[b][j].setAllPassLR4(fs, cutoffs[j]);
                    apR[b][j].setAllPassLR4(fs, cutoffs[j]);
                }
            }
            resetStates();
        }
        for (int i = 0; i < count; ++i) {
            const auto& s = specs[i];
            auto& bs = band[i];
            bs.thrDb = clampd(s.thresholdDb, -60.0, 0.0);
            bs.ratio = clampd(s.ratio, 1.0, 30.0);
            bs.kneeDb = clampd(s.kneeDb, 0.0, 24.0);
            bs.preLin = dbToLin(clampd(s.preGainDb, -12.0, 12.0));
            bs.postLin = dbToLin(clampd(s.postGainDb, -12.0, 12.0));
            bs.attCoef = std::exp(-1.0 / (clampd(s.attackMs, 0.5, 250.0) * 1e-3 * fs));
            bs.relCoef = std::exp(-1.0 / (clampd(s.releaseMs, 8.0, 1500.0) * 1e-3 * fs));
        }
    }

    inline void process(double& l, double& r) {
        if (numBands <= 0) return;
        double bL[SPKEQ_MAX_MBC], bR[SPKEQ_MAX_MBC];
        double remL = l, remR = r;
        for (int i = 0; i < numBands - 1; ++i) {
            double loL, hiL, loR, hiR;
            xoL[i].split(remL, loL, hiL);
            xoR[i].split(remR, loR, hiR);
            for (int j = i + 1; j < numBands - 1; ++j) {
                loL = apL[i][j].process(loL);
                loR = apR[i][j].process(loR);
            }
            bL[i] = loL; bR[i] = loR;
            remL = hiL;  remR = hiR;
        }
        bL[numBands - 1] = remL;
        bR[numBands - 1] = remR;

        double sumL = 0.0, sumR = 0.0;
        for (int i = 0; i < numBands; ++i) {
            auto& bs = band[i];
            double xl = bL[i] * bs.preLin;
            double xr = bR[i] * bs.preLin;
            double pk = std::max(std::fabs(xl), std::fabs(xr));
            double rms = std::sqrt(0.5 * (xl * xl + xr * xr));
            double det = 0.60 * rms + 0.40 * pk;
            double c = (det > bs.env) ? bs.attCoef : bs.relCoef;
            bs.env = flushDenorm(det + c * (bs.env - det));

            double grDb = 0.0;
            if (bs.ratio > 1.001 && bs.env > 1e-9) {
                double over = linToDb(bs.env) - bs.thrDb;
                double halfK = bs.kneeDb * 0.5;
                double slope = 1.0 - 1.0 / bs.ratio;
                if (bs.kneeDb > 0.05 && std::fabs(over) < halfK) {
                    double t = over + halfK;
                    grDb = -slope * (t * t) / (2.0 * bs.kneeDb);
                } else if (over >= halfK) {
                    grDb = -slope * over;
                }
            }
            double g = dbToLin(grDb) * bs.postLin;
            sumL += xl * g;
            sumR += xr * g;
        }
        l = sumL; r = sumR;
    }
};

// 1.5 ms look-ahead stereo-linked 2x-interpolated true-peak limiter + per-unit asymmetric ceiling guard
// Protects the smaller 1012H earpiece from buzzing at high volume without unnecessarily ducking 1216.
struct LookAheadLimiter {
    double bufL[kMaxLookahead] = {};
    double bufR[kMaxLookahead] = {};
    double pkRing[kMaxLookahead] = {};
    int64_t dqIdx[kMaxLookahead] = {};
    int dqHead = 0, dqTail = 0;
    int delay = 72, writePos = 0;
    int64_t sampleSeq = 0;
    double histL[4] = {}, histR[4] = {};

    double thrLin = 0.70794578, thrDb = -3.0, ratio = 16.0;
    double ceilLinL = 0.944, ceilLinR = 0.944;
    double attCoef = 0.96, relCoef = 0.999, gainSmooth = 1.0;

    void init(double fs) {
        delay = std::max(16, std::min(kMaxLookahead - 2, (int)std::llround(0.0015 * fs)));
        configure(fs, -3.0f, 16.0f, 50.0f, -0.5f, -0.5f);
        reset();
    }

    void reset() {
        std::memset(bufL, 0, sizeof(bufL));
        std::memset(bufR, 0, sizeof(bufR));
        std::memset(pkRing, 0, sizeof(pkRing));
        std::memset(histL, 0, sizeof(histL));
        std::memset(histR, 0, sizeof(histR));
        dqHead = 0; dqTail = 0; writePos = 0; sampleSeq = 0;
        gainSmooth = 1.0;
    }

    void configure(double fs, float thresholdDb, float ratioIn, float releaseMs,
                   float ceilDbL, float ceilDbR) {
        thrDb = clampd(thresholdDb, -24.0, -0.3);
        thrLin = dbToLin(thrDb);
        ratio = clampd(ratioIn, 2.0, 100.0);
        ceilLinL = dbToLin(clampd(ceilDbL, -12.0, -0.15));
        ceilLinR = dbToLin(clampd(ceilDbR, -12.0, -0.15));
        attCoef = std::exp(-3.2 / (double)delay);
        relCoef = std::exp(-1.0 / (clampd(releaseMs, 10.0, 1000.0) * 1e-3 * fs));
    }

    static inline double truePeak2x(double* h, double x) {
        h[0] = h[1]; h[1] = h[2]; h[2] = h[3]; h[3] = x;
        double mid = (-h[0] + 9.0 * h[1] + 9.0 * h[2] - h[3]) * 0.0625;
        return std::max(std::fabs(h[2]), std::fabs(mid));
    }

    static inline double softClipTo(double x, double ceilLin) {
        double knee = ceilLin * 0.88;
        double head = ceilLin - knee;
        double ax = std::fabs(x);
        if (ax <= knee || head <= 1e-6) return x;
        double y = knee + head * std::tanh((ax - knee) / head);
        return (x >= 0.0) ? y : -y;
    }

    inline void process(double& l, double& r) {
        double tp = std::max(truePeak2x(histL, l), truePeak2x(histR, r));
        bufL[writePos] = l;
        bufR[writePos] = r;
        pkRing[writePos] = tp;

        int64_t expire = sampleSeq - delay;
        while (dqHead != dqTail && dqIdx[dqHead] <= expire) {
            dqHead = (dqHead + 1) % kMaxLookahead;
        }
        while (dqHead != dqTail) {
            int back = (dqTail - 1 + kMaxLookahead) % kMaxLookahead;
            if (pkRing[dqIdx[back] % delay] <= tp) dqTail = back;
            else break;
        }
        dqIdx[dqTail] = sampleSeq;
        dqTail = (dqTail + 1) % kMaxLookahead;
        double winPeak = pkRing[dqIdx[dqHead] % delay];

        double readL = bufL[(writePos + 1) % delay];
        double readR = bufR[(writePos + 1) % delay];
        writePos = (writePos + 1) % delay;
        sampleSeq++;

        double targetG = 1.0;
        if (winPeak > thrLin) {
            double overDb = linToDb(winPeak) - thrDb;
            double grDb = overDb * (1.0 - 1.0 / ratio);
            targetG = dbToLin(-grDb);
        }
        double c = (targetG < gainSmooth) ? attCoef : relCoef;
        gainSmooth = targetG + c * (gainSmooth - targetG);
        if (winPeak * gainSmooth > 0.985) {
            gainSmooth = 0.985 / winPeak;
        }

        l = softClipTo(readL * gainSmooth, ceilLinL);
        r = softClipTo(readR * gainSmooth, ceilLinR);
    }
};

class SpkEqEngine {
public:
    void prepare(double sampleRate) {
        fs_ = clampd(sampleRate, 8000.0, 384000.0);
        smoothCoef_ = std::exp(-1.0 / (0.015 * fs_));
        widthCoef_ = std::exp(-1.0 / (0.030 * fs_));
        xfadeLen_ = std::max(64, (int)std::llround(0.018 * fs_));
        vbass_.init(fs_);
        widener_.init(fs_);
        limiter_.init(fs_);
        banks_[0].reset();
        banks_[1].reset();
        mbc_.resetStates();
        if (hasParams_) applyParams(lastParams_, true);
    }

    void reset() {
        banks_[0].reset(); banks_[1].reset();
        vbass_.reset(); widener_.reset();
        mbc_.resetStates(); limiter_.reset();
        xfadePos_ = xfadeLen_;
    }

    int lookaheadFrames() const { return limiter_.delay; }
    double sampleRate() const { return fs_; }
    uint32_t currentSeq() const { return hasParams_ ? lastParams_.seq : 0u; }

    void applyParams(const SpkEqParamBlock& p, bool immediate = false) {
        if (!spkeq_validate_params(&p)) return;
        bool eqChanged = !hasParams_
            || p.hpfHzL != lastParams_.hpfHzL
            || p.hpfHzR != lastParams_.hpfHzR
            || p.eqCountL != lastParams_.eqCountL
            || p.eqCountR != lastParams_.eqCountR
            || (p.eqCountL > 0 && std::memcmp(p.eqL, lastParams_.eqL, p.eqCountL * sizeof(SpkEqBiquadSpec)) != 0)
            || (p.eqCountR > 0 && std::memcmp(p.eqR, lastParams_.eqR, p.eqCountR * sizeof(SpkEqBiquadSpec)) != 0);

        targetWet_ = (p.flags & SPKEQ_FLAG_ENABLED) ? 1.0 : 0.0;
        targetInL_ = dbToLin(clampd(p.inputGainDbL, -24.0, 18.0));
        targetInR_ = dbToLin(clampd(p.inputGainDbR, -24.0, 18.0));
        targetVbass_ = clampd(p.vbassAmount, 0.0, 1.0);
        targetVbWL_ = clampd(p.vbassWeightL, 0.0, 1.5);
        targetVbWR_ = clampd(p.vbassWeightR, 0.0, 1.5);
        bool landscape = (p.flags & SPKEQ_FLAG_LANDSCAPE) != 0;
        targetWidth_ = landscape ? clampd(p.widthAmount, 0.0, 1.0) : 0.0;
        mbcEnabled_ = (p.flags & SPKEQ_FLAG_MBC) != 0 && p.mbcCount > 0;
        limEnabled_ = (p.flags & SPKEQ_FLAG_LIMITER) != 0;

        if (mbcEnabled_) mbc_.configure(fs_, p.mbc, (int)p.mbcCount);
        limiter_.configure(fs_, p.limThresholdDb, p.limRatio, p.limReleaseMs,
                           p.limCeilDbL, p.limCeilDbR);

        if (eqChanged || immediate) {
            if (immediate || !hasParams_) {
                banks_[activeBank_].build(fs_, p);
                banks_[activeBank_].reset();
                xfadePos_ = xfadeLen_;
            } else {
                int nextBank = 1 - activeBank_;
                banks_[nextBank].build(fs_, p);
                banks_[nextBank].reset();
                prevBank_ = activeBank_;
                activeBank_ = nextBank;
                xfadePos_ = 0;
            }
        }
        if (immediate) {
            curWet_ = targetWet_; curInL_ = targetInL_; curInR_ = targetInR_;
            curVbass_ = targetVbass_; curVbWL_ = targetVbWL_; curVbWR_ = targetVbWR_;
            curWidth_ = targetWidth_;
        }
        lastParams_ = p;
        hasParams_ = true;
    }

    void processStereo(const float* in, float* out, int frames, bool accumulate = false) {
        if (frames <= 0 || !in || !out) return;
        if (!hasParams_) {
            if (accumulate) {
                for (int i = 0; i < frames * 2; ++i) out[i] += in[i];
            } else if (in != out) {
                std::memcpy(out, in, (size_t)frames * 2 * sizeof(float));
            }
            return;
        }
        for (int i = 0; i < frames; ++i) {
            double dryL = in[i * 2];
            double dryR = in[i * 2 + 1];
            if (!std::isfinite(dryL) || !std::isfinite(dryR)) {
                reset();
                if (!accumulate) { out[i * 2] = 0.0f; out[i * 2 + 1] = 0.0f; }
                continue;
            }

            curWet_   = targetWet_   + smoothCoef_ * (curWet_   - targetWet_);
            curInL_   = targetInL_   + smoothCoef_ * (curInL_   - targetInL_);
            curInR_   = targetInR_   + smoothCoef_ * (curInR_   - targetInR_);
            curVbass_ = targetVbass_ + smoothCoef_ * (curVbass_ - targetVbass_);
            curVbWL_  = targetVbWL_  + smoothCoef_ * (curVbWL_  - targetVbWL_);
            curVbWR_  = targetVbWR_  + smoothCoef_ * (curVbWR_  - targetVbWR_);
            curWidth_ = targetWidth_ + widthCoef_  * (curWidth_ - targetWidth_);

            if (curWet_ < 1e-5 && targetWet_ == 0.0) {
                if (accumulate) { out[i * 2] += (float)dryL; out[i * 2 + 1] += (float)dryR; }
                else { out[i * 2] = (float)dryL; out[i * 2 + 1] = (float)dryR; }
                continue;
            }

            double l = dryL * curInL_;
            double r = dryR * curInR_;

            // 1. Asymmetric Virtual Bass (harvest sub before HPF, inject weighted toward 1216 woofer)
            double vbAdd = 0.0;
            if (curVbass_ > 1e-4) {
                vbAdd = vbass_.processMono(0.5 * (l + r)) * (2.60 * curVbass_);
            }

            // 2. Minimum-phase double-precision RBJ IIR biquad chain (18 ms click-free crossfade)
            if (xfadePos_ < xfadeLen_) {
                double oldL = l, oldR = r;
                banks_[prevBank_].process(oldL, oldR);
                banks_[activeBank_].process(l, r);
                double a = 0.5 * (1.0 - std::cos(kPi * (double)xfadePos_ / (double)xfadeLen_));
                l = oldL + a * (l - oldL);
                r = oldR + a * (r - oldR);
                xfadePos_++;
            } else {
                banks_[activeBank_].process(l, r);
            }

            // Asymmetric harmonic injection: 1216 gets 1.0x, 1012H gets 0.25x
            l += vbAdd * curVbWL_;
            r += vbAdd * curVbWR_;

            // 3. Landscape RACE XTC stereo widener (420 Hz crossover protects 1012H)
            if (curWidth_ > 1e-4) {
                widener_.process(l, r, curWidth_);
            }

            // 4. Phase-coherent LR4 5-band soft-knee MBC
            if (mbcEnabled_) {
                mbc_.process(l, r);
            }

            // 5. 1.5 ms look-ahead stereo-linked limiter + per-unit excursion ceiling guard
            // 耳机纯净模式（limEnabled_=false 且 ceil>=0dB）完全直通，零 1.5ms 延迟、零削波染色
            if (limEnabled_) {
                limiter_.process(l, r);
            } else if (limiter_.ceilLinL < 0.999 || limiter_.ceilLinR < 0.999) {
                l = LookAheadLimiter::softClipTo(l, limiter_.ceilLinL);
                r = LookAheadLimiter::softClipTo(r, limiter_.ceilLinR);
            }

            double outL = dryL + curWet_ * (l - dryL);
            double outR = dryR + curWet_ * (r - dryR);
            if (!std::isfinite(outL)) outL = 0.0;
            if (!std::isfinite(outR)) outR = 0.0;
            if (accumulate) {
                out[i * 2]     += (float)outL;
                out[i * 2 + 1] += (float)outR;
            } else {
                out[i * 2]     = (float)outL;
                out[i * 2 + 1] = (float)outR;
            }
        }
    }

private:
    double fs_ = 48000.0;
    double smoothCoef_ = 0.9986;
    double widthCoef_ = 0.9993;
    int xfadeLen_ = 864;
    int xfadePos_ = 864;
    int activeBank_ = 0, prevBank_ = 0;

    double targetWet_ = 0.0, curWet_ = 0.0;
    double targetInL_ = 1.0, curInL_ = 1.0;
    double targetInR_ = 1.0, curInR_ = 1.0;
    double targetVbass_ = 0.0, curVbass_ = 0.0;
    double targetVbWL_ = 1.0, curVbWL_ = 1.0;
    double targetVbWR_ = 1.0, curVbWR_ = 1.0;
    double targetWidth_ = 0.0, curWidth_ = 0.0;

    bool mbcEnabled_ = false;
    bool limEnabled_ = true;
    bool hasParams_ = false;
    SpkEqParamBlock lastParams_ = {};

    EqBank banks_[2];
    VirtualBass vbass_;
    StereoWidener widener_;
    MultibandComp mbc_;
    LookAheadLimiter limiter_;
};

} // namespace spkeq
