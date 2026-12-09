/**
 * @file usb2_screen_codec.h
 * @module system/usb/usb2
 * @brief Fast NEON-accelerated RLE16 screen mirror codec for USB2 transport
 * @author Mfweb <h@i2s.io>
 * @date 2026-12-06
 */

#ifndef KC908_USB2_SCREEN_CODEC_H
#define KC908_USB2_SCREEN_CODEC_H

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

/* Extended PackBits RLE16 wire format (little-endian uint16_t pixels):
 *   control byte b:
 *     0x00..0x7F : literal run of (b + 1) pixels (1..128), followed by (b + 1) * 2 LE bytes
 *     0x80..0xFE : short repeat of (b - 0x80 + 2) copies (2..128) of next 2-byte LE pixel
 *     0xFF       : long repeat: uint16_t LE count (1..65535), followed by 2-byte LE pixel
 */

/* Worst-case encoded buffer size in bytes for pixel_count uint16_t pixels. */
size_t kc_usb2_screen_rle16_max_bytes(size_t pixel_count);

/* Encode pixel_count RGB565 pixels into dst (capacity dst_cap).
 * Returns encoded byte length (>0 for pixel_count>0), or 0 if dst_cap is insufficient or args
 * invalid. Passing dst_cap == pixel_count * 2 lets callers automatically bail out early and
 * fall back to RAW whenever RLE16 would not shrink the frame. */
size_t kc_usb2_screen_rle16_encode(const uint16_t *src, size_t pixel_count, uint8_t *dst,
                                   size_t dst_cap);

/* Encode a (w x h) sub-rectangle directly from a strided RGB565 framebuffer (zero copy).
 * Output stream decodes identically via kc_usb2_screen_rle16_decode(..., w * h). */
size_t kc_usb2_screen_rle16_encode_rect(const uint16_t *fb, size_t stride_pixels, uint32_t x,
                                        uint32_t y, uint32_t w, uint32_t h, uint8_t *dst,
                                        size_t dst_cap);

/* Decode an RLE16 stream of src_len bytes into dst expecting exactly pixel_count pixels.
 * Returns 0 on exact match, or negative errno (-EINVAL, -EBADMSG, -EOVERFLOW) on corrupt input. */
int kc_usb2_screen_rle16_decode(const uint8_t *src, size_t src_len, uint16_t *dst,
                                size_t pixel_count);

#ifdef __cplusplus
}
#endif

#endif
