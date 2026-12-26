/**
 * @file usb2_screen_codec.c
 * @module system/usb/usb2
 * @brief Fast NEON-accelerated RLE16 screen mirror codec for USB2 transport
 * @author Mfweb <h@i2s.io>
 * @date 2026-12-06
 */

#include "kc908/usb/usb2/usb2_screen_codec.h"
#include <errno.h>
#include <string.h>

#ifndef EBADMSG
#define EBADMSG 74
#endif
#ifndef EOVERFLOW
#define EOVERFLOW 75
#endif

#if defined(KC_USB2_SCREEN_USE_A9_ASM) && defined(__arm__) && !defined(__ARMEB__) && \
    !defined(KC_USB2_NO_ASM)
#define KC_USB2_SCREEN_A9_ENABLED 1
extern size_t kc_usb2_screen_rle16_encode_a9(const uint16_t *src, size_t pixel_count, uint8_t *dst,
                                             size_t dst_cap);
#else
#define KC_USB2_SCREEN_A9_ENABLED 0
#endif

#if defined(__ARM_NEON) && !KC_USB2_SCREEN_A9_ENABLED
#include <arm_neon.h>
#endif

#define RLE16_MAX_LITERAL 128u
#define RLE16_MAX_SHORT_REPEAT 128u
#define RLE16_MAX_LONG_REPEAT 65535u

size_t kc_usb2_screen_rle16_max_bytes(size_t pixel_count) {
    if (!pixel_count)
        return 0u;
    /* Worst case: 1 control byte per 128 literal pixels plus 2 bytes per pixel. */
    size_t headers = (pixel_count + RLE16_MAX_LITERAL - 1u) / RLE16_MAX_LITERAL;
    return pixel_count * 2u + headers;
}

size_t kc_usb2_screen_rle16_encode(const uint16_t *src, size_t pixel_count, uint8_t *dst,
                                   size_t dst_cap) {
#if KC_USB2_SCREEN_A9_ENABLED
    return kc_usb2_screen_rle16_encode_a9(src, pixel_count, dst, dst_cap);
#else
    if (!pixel_count)
        return 0u;
    if (!src || !dst)
        return 0u;

    size_t i = 0u;
    size_t out = 0u;
    while (i < pixel_count) {
        uint16_t v = src[i];
        if (i + 1u < pixel_count && src[i + 1u] == v) {
            size_t run = 2u;
#ifdef __ARM_NEON
            uint16x8_t vdup = vdupq_n_u16(v);
            while (i + run + 8u <= pixel_count && run + 8u <= RLE16_MAX_LONG_REPEAT) {
                uint16x8_t chunk = vld1q_u16(src + i + run);
                uint16x8_t eq = vceqq_u16(chunk, vdup);
                uint64x2_t eq64 = vreinterpretq_u64_u16(eq);
                if ((vgetq_lane_u64(eq64, 0) & vgetq_lane_u64(eq64, 1)) != UINT64_MAX)
                    break;
                run += 8u;
            }
#endif
            while (i + run < pixel_count && run < RLE16_MAX_LONG_REPEAT && src[i + run] == v)
                run++;
            if (run <= RLE16_MAX_SHORT_REPEAT) {
                if (out + 3u > dst_cap)
                    return 0u;
                dst[out++] = (uint8_t)(0x80u + (run - 2u));
            } else {
                if (out + 5u > dst_cap)
                    return 0u;
                dst[out++] = 0xFFu;
                dst[out++] = (uint8_t)(run & 0xFFu);
                dst[out++] = (uint8_t)((run >> 8) & 0xFFu);
            }
            dst[out++] = (uint8_t)(v & 0xFFu);
            dst[out++] = (uint8_t)((v >> 8) & 0xFFu);
            i += run;
        } else {
            size_t lit_start = i;
            i++;
            while (i < pixel_count && (i - lit_start) < RLE16_MAX_LITERAL) {
                /* Break literal only for runs of 3+ identical pixels: a 2-pixel repeat costs 3 B
                 * vs 4 B literal, but splitting an active literal costs 1 extra header byte (wash).
                 */
                if (i + 2u < pixel_count && src[i] == src[i + 1u] && src[i] == src[i + 2u])
                    break;
                i++;
            }
            size_t lit = i - lit_start;
            size_t need = 1u + lit * 2u;
            if (out + need > dst_cap)
                return 0u;
            dst[out++] = (uint8_t)(lit - 1u);
            memcpy(dst + out, src + lit_start, lit * 2u);
            out += lit * 2u;
        }
    }
    return out;
#endif
}

size_t kc_usb2_screen_rle16_encode_rect(const uint16_t *fb, size_t stride_pixels, uint32_t x,
                                        uint32_t y, uint32_t w, uint32_t h, uint8_t *dst,
                                        size_t dst_cap) {
    if (!fb || !dst || !w || !h || (size_t)x + (size_t)w > stride_pixels)
        return 0u;
    if (x == 0u && (size_t)w == stride_pixels)
        return kc_usb2_screen_rle16_encode(fb + (size_t)y * stride_pixels, (size_t)w * (size_t)h,
                                           dst, dst_cap);
    size_t out = 0u;
    for (uint32_t row = 0u; row < h; row++) {
        const uint16_t *line = fb + (size_t)(y + row) * stride_pixels + (size_t)x;
        size_t n = kc_usb2_screen_rle16_encode(line, (size_t)w, dst + out, dst_cap - out);
        if (!n)
            return 0u;
        out += n;
    }
    return out;
}

int kc_usb2_screen_rle16_decode(const uint8_t *src, size_t src_len, uint16_t *dst,
                                size_t pixel_count) {
    if (!pixel_count)
        return src_len == 0u ? 0 : -EBADMSG;
    if (!src || !dst)
        return -EINVAL;

    size_t in = 0u;
    size_t out = 0u;
    while (in < src_len) {
        uint8_t tag = src[in++];
        if (tag < 0x80u) {
            size_t count = (size_t)tag + 1u;
            size_t bytes = count * 2u;
            if (in + bytes > src_len)
                return -EBADMSG;
            if (out + count > pixel_count)
                return -EOVERFLOW;
            memcpy(dst + out, src + in, bytes);
            in += bytes;
            out += count;
        } else if (tag < 0xFFu) {
            size_t count = (size_t)(tag - 0x80u) + 2u;
            if (in + 2u > src_len)
                return -EBADMSG;
            if (out + count > pixel_count)
                return -EOVERFLOW;
            uint16_t px = (uint16_t)src[in] | ((uint16_t)src[in + 1u] << 8);
            in += 2u;
            for (size_t k = 0u; k < count; k++)
                dst[out + k] = px;
            out += count;
        } else {
            if (in + 4u > src_len)
                return -EBADMSG;
            size_t count = (size_t)((uint16_t)src[in] | ((uint16_t)src[in + 1u] << 8));
            uint16_t px = (uint16_t)src[in + 2u] | ((uint16_t)src[in + 3u] << 8);
            in += 4u;
            if (count == 0u)
                return -EBADMSG;
            if (out + count > pixel_count)
                return -EOVERFLOW;
            for (size_t k = 0u; k < count; k++)
                dst[out + k] = px;
            out += count;
        }
    }
    return out == pixel_count ? 0 : -EBADMSG;
}
