/**
 * @file usb2_iq_codec.c
 * @module system/usb/usb2
 * @brief USB2 IQ codec, shared-memory ring, and link service (usb2_iq_codec)
 * @author Mfweb <h@i2s.io>
 * @date 2026-12-02
 */

#include "kc908/usb/usb2/usb2_iq_codec.h"
#include <errno.h>
#include <string.h>

#ifndef EBADMSG
#define EBADMSG 74
#endif

#if defined(KC_USB2_IQ_USE_A9_ASM) && defined(__arm__) && !defined(__ARMEB__) && \
    !defined(KC_USB2_NO_ASM)
#define KC_USB2_IQ_A9_ENABLED 1
extern uint32_t kc_usb2_iq_analyze_block_a9(const int16_t *p, size_t n);
extern size_t kc_usb2_iq_pack8_shift_a9(const int16_t *p, size_t n, int tz, uint8_t *out);
extern size_t kc_usb2_iq_pack12_shift_a9(const int16_t *p, size_t n, int tz, uint8_t *out);
extern size_t kc_usb2_iq_pack10_shift_a9(const int16_t *p, size_t n, int tz, uint8_t *out);
extern size_t kc_usb2_iq_pack14_shift_a9(const int16_t *p, size_t n, int tz, uint8_t *out);
extern size_t kc_usb2_iq_pack_gen_shift_a9(const int16_t *p, size_t n, int tz, int k,
                                           uint8_t *out);
extern uint32_t kc_usb2_crc32_slice4_a9(uint32_t crc, const uint8_t *p, size_t len,
                                        const uint32_t *tables);
#else
#define KC_USB2_IQ_A9_ENABLED 0
#endif

#if defined(__ARM_NEON) && !KC_USB2_IQ_A9_ENABLED
#include <arm_neon.h>
#endif

uint32_t kc_usb2_crc32(const void *data, size_t len) {
#if KC_USB2_IQ_A9_ENABLED
    static uint32_t tables[4][256];
    static int ready = 0;
    if (!__atomic_load_n(&ready, __ATOMIC_ACQUIRE)) {
        for (uint32_t i = 0; i < 256u; i++) {
            uint32_t c = i;
            for (unsigned b = 0; b < 8u; b++)
                c = (c & 1u) ? (UINT32_C(0xEDB88320) ^ (c >> 1)) : (c >> 1);
            tables[0][i] = c;
        }
        for (uint32_t i = 0; i < 256u; i++) {
            uint32_t c = tables[0][i];
            for (unsigned s = 1; s < 4u; s++) {
                c = (c >> 8) ^ tables[0][c & 0xFFu];
                tables[s][i] = c;
            }
        }
        __atomic_store_n(&ready, 1, __ATOMIC_RELEASE);
    }
    if (!data && len)
        return 0u;
    if (!len)
        return 0u;
    uint32_t crc = kc_usb2_crc32_slice4_a9(UINT32_C(0xFFFFFFFF), (const uint8_t *)data, len,
                                           &tables[0][0]);
    return crc ^ UINT32_C(0xFFFFFFFF);
#else
    static uint32_t table[256];
    static int ready = 0;
    if (!ready) {
        for (uint32_t i = 0; i < 256u; i++) {
            uint32_t c = i;
            for (unsigned b = 0; b < 8u; b++)
                c = (c & 1u) ? (UINT32_C(0xEDB88320) ^ (c >> 1)) : (c >> 1);
            table[i] = c;
        }
        ready = 1;
    }
    if (!data && len)
        return 0u;
    const uint8_t *p = (const uint8_t *)data;
    uint32_t crc = UINT32_C(0xFFFFFFFF);
    for (size_t i = 0; i < len; i++)
        crc = table[(crc ^ p[i]) & 0xFFu] ^ (crc >> 8);
    return crc ^ UINT32_C(0xFFFFFFFF);
#endif
}

uint32_t kc_usb2_iq_max_rate_hz(uint32_t mode, uint32_t codec) {
    if (mode == KC_USB2_IQ_MODE_DEMOD)
        return codec == KC_USB2_IQ_CODEC_PCM16 ? UINT32_C(32000) : 0u;
    if (mode > KC_USB2_IQ_MODE_DEMOD)
        return 0u;
    switch (codec) {
        case KC_USB2_IQ_CODEC_CS16:
            return mode == KC_USB2_IQ_MODE_TAP ? KC_USB2_IQ_MAX_RATE_BP_TAP_HZ
                                               : KC_USB2_IQ_MAX_RATE_CS16_HZ;
        case KC_USB2_IQ_CODEC_BLOCK_BP:
            return mode == KC_USB2_IQ_MODE_TAP ? KC_USB2_IQ_MAX_RATE_BP_TAP_HZ
                                               : KC_USB2_IQ_MAX_RATE_BP_WIDE_HZ;
        case KC_USB2_IQ_CODEC_PACK12:
            return mode == KC_USB2_IQ_MODE_TAP ? KC_USB2_IQ_MAX_RATE_BP_TAP_HZ
                                               : KC_USB2_IQ_MAX_RATE_PACK12_HZ;
        default:
            return 0u;
    }
}

int kc_usb2_iq_validate_rate(uint32_t mode, uint32_t codec, uint32_t requested_rate_hz,
                             uint32_t flags, uint32_t *granted_rate_hz, uint32_t *max_rate_hz) {
    uint32_t ceiling = kc_usb2_iq_max_rate_hz(mode, codec);
    if (!ceiling)
        return -EINVAL;
    if (max_rate_hz)
        *max_rate_hz = ceiling;
    if (mode == KC_USB2_IQ_MODE_DEMOD) {
        uint32_t rate = requested_rate_hz ? requested_rate_hz : ceiling;
        if (rate != 32000u && rate != 16000u && rate != 8000u) {
            if ((flags & KC_USB2_IQ_FLAG_CLAMP_RATE) && rate > ceiling)
                rate = ceiling;
            else
                return -ERANGE;
        }
        if (granted_rate_hz)
            *granted_rate_hz = rate;
        return 0;
    }
    if (mode == KC_USB2_IQ_MODE_TAP && requested_rate_hz == 0u) {
        if (granted_rate_hz)
            *granted_rate_hz = 0u;
        return 0;
    }
    if (requested_rate_hz < KC_USB2_IQ_MIN_RATE_HZ)
        return -ERANGE;
    if (requested_rate_hz > ceiling) {
        if (flags & KC_USB2_IQ_FLAG_CLAMP_RATE) {
            if (granted_rate_hz)
                *granted_rate_hz = ceiling;
            return 0;
        }
        return -ERANGE;
    }
    if (granted_rate_hz)
        *granted_rate_hz = requested_rate_hz;
    return 0;
}

size_t kc_usb2_iq_encode_bound(uint32_t codec, size_t n_iq) {
    if (n_iq > SIZE_MAX / 8u)
        return 0u;
    switch (codec) {
        case KC_USB2_IQ_CODEC_CS16:
            return n_iq * 4u;
        case KC_USB2_IQ_CODEC_PACK12:
            return n_iq * 3u;
        case KC_USB2_IQ_CODEC_BLOCK_BP: {
            size_t blocks = (n_iq + KC_USB2_IQ_BP_BLOCK_SAMPLES - 1u) / KC_USB2_IQ_BP_BLOCK_SAMPLES;
            return n_iq * 4u + blocks;
        }
        default:
            return 0u;
    }
}

static size_t encode_pack12(const int16_t *in, size_t n_iq, uint8_t *out) {
#if KC_USB2_IQ_A9_ENABLED
    return kc_usb2_iq_pack12_shift_a9(in, n_iq * 2u, 4, out);
#else
    size_t o = 0u;
    for (size_t i = 0; i < n_iq; i++) {
        uint32_t a = (uint32_t)(uint16_t)(in[2u * i] >> 4) & 0xFFFu;
        uint32_t b = (uint32_t)(uint16_t)(in[2u * i + 1u] >> 4) & 0xFFFu;
        out[o++] = (uint8_t)(a & 0xFFu);
        out[o++] = (uint8_t)((a >> 8) | ((b & 0x0Fu) << 4));
        out[o++] = (uint8_t)(b >> 4);
    }
    return o;
#endif
}

static int decode_pack12(const uint8_t *src, size_t src_len, int16_t *dst, size_t n_iq) {
    if (src_len != n_iq * 3u)
        return -EBADMSG;
    size_t o = 0u;
    for (size_t i = 0; i < n_iq; i++) {
        uint32_t b0 = src[o++];
        uint32_t b1 = src[o++];
        uint32_t b2 = src[o++];
        uint32_t a = b0 | ((b1 & 0x0Fu) << 8);
        uint32_t b = (b1 >> 4) | (b2 << 4);
        dst[2u * i] = (int16_t)(a << 4);
        dst[2u * i + 1u] = (int16_t)(b << 4);
    }
    return 0;
}

static inline void analyze_block(const int16_t *p, size_t n, int *out_tz, int *out_k) {
    uint16_t sign_mask = 0u;
    uint16_t or_mask = 0u;
#if KC_USB2_IQ_A9_ENABLED
    uint32_t packed = kc_usb2_iq_analyze_block_a9(p, n);
    sign_mask = (uint16_t)(packed & 0xFFFFu);
    or_mask = (uint16_t)(packed >> 16);
#else
    size_t i = 0u;
#ifdef __ARM_NEON
    uint16x8_t vsign = vdupq_n_u16(0);
    uint16x8_t vor = vdupq_n_u16(0);
    for (; i + 8u <= n; i += 8u) {
        int16x8_t v = vld1q_s16(p + i);
        int16x8_t s = vshrq_n_s16(v, 15);
        vsign = vorrq_u16(vsign, vreinterpretq_u16_s16(veorq_s16(v, s)));
        vor = vorrq_u16(vor, vreinterpretq_u16_s16(v));
    }
    uint16x4_t s4 = vorr_u16(vget_low_u16(vsign), vget_high_u16(vsign));
    uint16x4_t o4 = vorr_u16(vget_low_u16(vor), vget_high_u16(vor));
    uint16_t stmp[4], otmp[4];
    vst1_u16(stmp, s4);
    vst1_u16(otmp, o4);
    sign_mask = (uint16_t)(stmp[0] | stmp[1] | stmp[2] | stmp[3]);
    or_mask = (uint16_t)(otmp[0] | otmp[1] | otmp[2] | otmp[3]);
#endif
    for (; i < n; i++) {
        uint16_t u = (uint16_t)p[i];
        sign_mask |= (uint16_t)(p[i] ^ (p[i] >> 15));
        or_mask |= u;
    }
#endif
    if (or_mask == 0u) {
        *out_tz = 0;
        *out_k = 0;
        return;
    }
    int tz = __builtin_ctz((unsigned)or_mask);
    if (tz > 7)
        tz = 7;
    uint16_t shifted_sign = (uint16_t)(sign_mask >> tz);
    int k;
    if (shifted_sign == 0u) {
        /* All non-zero values are -1 after shift (i.e. -(1 << tz)). */
        k = 1;
    } else {
        k = 32 - __builtin_clz((unsigned)shifted_sign) + 1;
        if (k > 16)
            k = 16;
    }
    /* Avoid unnecessary shift when k == 16 (raw copy is faster and identical size). */
    if (k == 16)
        tz = 0;
    *out_tz = tz;
    *out_k = k;
}

static size_t pack_bits_shifted(const int16_t *p, size_t n, int tz, int k, uint8_t *out) {
    if (k == 0)
        return 0u;
    if (k == 16 && tz == 0) {
        memcpy(out, p, n * 2u);
        return n * 2u;
    }
#if KC_USB2_IQ_A9_ENABLED
    if (k == 8)
        return kc_usb2_iq_pack8_shift_a9(p, n, tz, out);
    if (k == 12 && (n & 1u) == 0u)
        return kc_usb2_iq_pack12_shift_a9(p, n, tz, out);
    if (k == 10 && (n & 3u) == 0u)
        return kc_usb2_iq_pack10_shift_a9(p, n, tz, out);
    if (k == 14 && (n & 3u) == 0u)
        return kc_usb2_iq_pack14_shift_a9(p, n, tz, out);
    if (k < 16)
        return kc_usb2_iq_pack_gen_shift_a9(p, n, tz, k, out);
#endif
    int16_t shifted[KC_USB2_IQ_BP_BLOCK_SAMPLES * 2u];
    const int16_t *src = p;
    if (tz > 0) {
        for (size_t i = 0; i < n; i++)
            shifted[i] = (int16_t)(p[i] >> tz);
        src = shifted;
    }
    if (k == 8) {
        size_t i = 0u;
#if defined(__ARM_NEON) && !KC_USB2_IQ_A9_ENABLED
        for (; i + 8u <= n; i += 8u)
            vst1_s8((int8_t *)(out + i), vmovn_s16(vld1q_s16(src + i)));
#endif
        for (; i < n; i++)
            out[i] = (uint8_t)src[i];
        return n;
    }
    if (k == 12 && (n & 1u) == 0u) {
        size_t o = 0u;
        for (size_t i = 0; i < n; i += 2u) {
            uint32_t a = (uint32_t)(uint16_t)src[i] & 0xFFFu;
            uint32_t b = (uint32_t)(uint16_t)src[i + 1u] & 0xFFFu;
            out[o++] = (uint8_t)(a & 0xFFu);
            out[o++] = (uint8_t)((a >> 8) | ((b & 0x0Fu) << 4));
            out[o++] = (uint8_t)(b >> 4);
        }
        return o;
    }
    if (k == 10 && (n & 3u) == 0u) {
        size_t o = 0u;
        for (size_t i = 0; i < n; i += 4u) {
            uint64_t w = ((uint64_t)((uint32_t)(uint16_t)src[i] & 0x3FFu)) |
                         ((uint64_t)((uint32_t)(uint16_t)src[i + 1u] & 0x3FFu) << 10) |
                         ((uint64_t)((uint32_t)(uint16_t)src[i + 2u] & 0x3FFu) << 20) |
                         ((uint64_t)((uint32_t)(uint16_t)src[i + 3u] & 0x3FFu) << 30);
            uint32_t lo = (uint32_t)w;
            memcpy(out + o, &lo, 4u);
            out[o + 4u] = (uint8_t)(w >> 32);
            o += 5u;
        }
        return o;
    }
    if (k == 14 && (n & 3u) == 0u) {
        size_t o = 0u;
        for (size_t i = 0; i < n; i += 4u) {
            uint64_t w = ((uint64_t)((uint32_t)(uint16_t)src[i] & 0x3FFFu)) |
                         ((uint64_t)((uint32_t)(uint16_t)src[i + 1u] & 0x3FFFu) << 14) |
                         ((uint64_t)((uint32_t)(uint16_t)src[i + 2u] & 0x3FFFu) << 28) |
                         ((uint64_t)((uint32_t)(uint16_t)src[i + 3u] & 0x3FFFu) << 42);
            uint32_t lo = (uint32_t)w;
            memcpy(out + o, &lo, 4u);
            out[o + 4u] = (uint8_t)(w >> 32);
            out[o + 5u] = (uint8_t)(w >> 40);
            out[o + 6u] = (uint8_t)(w >> 48);
            o += 7u;
        }
        return o;
    }
    uint32_t acc = 0u;
    int cnt = 0;
    size_t pos = 0u;
    uint32_t mask = (1u << k) - 1u;
    for (size_t i = 0; i < n; i++) {
        acc |= ((uint32_t)(uint16_t)src[i] & mask) << cnt;
        cnt += k;
        while (cnt >= 16) {
            out[pos++] = (uint8_t)(acc & 0xFFu);
            out[pos++] = (uint8_t)((acc >> 8) & 0xFFu);
            acc >>= 16;
            cnt -= 16;
        }
    }
    while (cnt > 0) {
        out[pos++] = (uint8_t)(acc & 0xFFu);
        acc >>= 8;
        cnt -= 8;
    }
    return pos;
}

static size_t encode_block_bp(const int16_t *in, size_t n_iq, uint8_t *out) {
    size_t pos = 0u;
    for (size_t i = 0; i < n_iq; i += KC_USB2_IQ_BP_BLOCK_SAMPLES) {
        size_t cnt =
            (n_iq - i < KC_USB2_IQ_BP_BLOCK_SAMPLES) ? (n_iq - i) : KC_USB2_IQ_BP_BLOCK_SAMPLES;
        int tz = 0, k = 0;
        analyze_block(in + 2u * i, cnt * 2u, &tz, &k);
        out[pos++] = (uint8_t)(((unsigned)tz << 5) | (unsigned)k);
        pos += pack_bits_shifted(in + 2u * i, cnt * 2u, tz, k, out + pos);
    }
    return pos;
}

static int decode_block_bp(const uint8_t *src, size_t src_len, int16_t *dst, size_t n_iq) {
    size_t pos = 0u;
    for (size_t i = 0; i < n_iq; i += KC_USB2_IQ_BP_BLOCK_SAMPLES) {
        size_t cnt =
            (n_iq - i < KC_USB2_IQ_BP_BLOCK_SAMPLES) ? (n_iq - i) : KC_USB2_IQ_BP_BLOCK_SAMPLES;
        size_t nv = cnt * 2u;
        if (pos >= src_len)
            return -EBADMSG;
        uint8_t hdr = src[pos++];
        int tz = (int)(hdr >> 5);
        int k = (int)(hdr & 0x1Fu);
        if (k > 16 || tz > 7)
            return -EBADMSG;
        int16_t *out = dst + 2u * i;
        if (k == 0) {
            memset(out, 0, nv * sizeof(int16_t));
            continue;
        }
        size_t need_bytes = (nv * (size_t)k + 7u) / 8u;
        if (src_len - pos < need_bytes)
            return -EBADMSG;
        if (k == 16 && tz == 0) {
            memcpy(out, src + pos, nv * 2u);
            pos += nv * 2u;
            continue;
        }
        if (k == 8) {
            for (size_t j = 0; j < nv; j++) {
                int32_t v = (int8_t)src[pos + j];
                out[j] = (int16_t)((uint32_t)v << tz);
            }
            pos += nv;
            continue;
        }
        if (k == 12 && (nv & 1u) == 0u) {
            size_t p = pos;
            for (size_t j = 0; j < nv; j += 2u) {
                uint32_t b0 = src[p++];
                uint32_t b1 = src[p++];
                uint32_t b2 = src[p++];
                int32_t a = (int32_t)((b0 | ((b1 & 0x0Fu) << 8)) << 20) >> 20;
                int32_t b = (int32_t)(((b1 >> 4) | (b2 << 4)) << 20) >> 20;
                out[j] = (int16_t)((uint32_t)a << tz);
                out[j + 1u] = (int16_t)((uint32_t)b << tz);
            }
            pos = p;
            continue;
        }
        uint64_t acc = 0u;
        int cnt_bits = 0;
        size_t consumed = 0u;
        uint32_t mask = (k == 16) ? 0xFFFFu : ((1u << k) - 1u);
        int shift = 32 - k;
        for (size_t j = 0; j < nv; j++) {
            while (cnt_bits < k) {
                acc |= (uint64_t)src[pos + consumed] << cnt_bits;
                consumed++;
                cnt_bits += 8;
            }
            uint32_t raw = (uint32_t)(acc & mask);
            acc >>= k;
            cnt_bits -= k;
            int32_t sval = (int32_t)(raw << shift) >> shift;
            out[j] = (int16_t)((uint32_t)sval << tz);
        }
        pos += need_bytes;
    }
    return pos == src_len ? 0 : -EBADMSG;
}

size_t kc_usb2_iq_encode(uint32_t codec, const int16_t *src, size_t n_iq, uint8_t *dst,
                         size_t dst_cap) {
    if (!src || !dst || !n_iq)
        return 0u;
    size_t bound = kc_usb2_iq_encode_bound(codec, n_iq);
    if (!bound || dst_cap < bound)
        return 0u;
    switch (codec) {
        case KC_USB2_IQ_CODEC_CS16:
            memcpy(dst, src, n_iq * 4u);
            return n_iq * 4u;
        case KC_USB2_IQ_CODEC_PACK12:
            return encode_pack12(src, n_iq, dst);
        case KC_USB2_IQ_CODEC_BLOCK_BP:
            return encode_block_bp(src, n_iq, dst);
        default:
            return 0u;
    }
}

int kc_usb2_iq_decode(uint32_t codec, const uint8_t *src, size_t src_len, int16_t *dst,
                      size_t n_iq) {
    if (!src || !dst || !n_iq)
        return -EINVAL;
    switch (codec) {
        case KC_USB2_IQ_CODEC_CS16:
            if (src_len != n_iq * 4u)
                return -EBADMSG;
            memcpy(dst, src, src_len);
            return 0;
        case KC_USB2_IQ_CODEC_PACK12:
            return decode_pack12(src, src_len, dst, n_iq);
        case KC_USB2_IQ_CODEC_BLOCK_BP:
            return decode_block_bp(src, src_len, dst, n_iq);
        default:
            return -EINVAL;
    }
}
