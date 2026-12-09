/**
 * @file usb2_iq_codec.h
 * @module system/usb/usb2
 * @brief USB2 IQ codec, shared-memory ring, and link service (usb2_iq_codec interface)
 * @author Mfweb <h@i2s.io>
 * @date 2026-12-02
 */

#ifndef KC908_USB2_IQ_CODEC_H
#define KC908_USB2_IQ_CODEC_H

#include "usb2_link_protocol.h"
#include <stddef.h>
#include <stdint.h>

/* IEEE 802.3 CRC32 used on USB2 control headers. */
uint32_t kc_usb2_crc32(const void *data, size_t len);

/* Return the hard safe sample-rate ceiling (Hz) for a given (mode, codec) pair,
 * enforcing KC_USB2_WIRE_BUDGET_BPS (25 MB/s) so USB 2.0 keeps >=40% headroom.
 * Returns 0 if mode or codec is invalid. */
uint32_t kc_usb2_iq_max_rate_hz(uint32_t mode, uint32_t codec);

/* Validate and optionally clamp a requested IQ configuration's mode/codec/rate.
 * When KC_USB2_IQ_FLAG_CLAMP_RATE is set, rates above the ceiling are clamped;
 * otherwise rates above the ceiling are rejected with -ERANGE.
 * For TAP mode, sample_rate_hz == 0 means "follow active receiver rate". */
int kc_usb2_iq_validate_rate(uint32_t mode, uint32_t codec, uint32_t requested_rate_hz,
                             uint32_t flags, uint32_t *granted_rate_hz, uint32_t *max_rate_hz);

/* Maximum worst-case encoded byte count for n_iq complex samples under codec. */
size_t kc_usb2_iq_encode_bound(uint32_t codec, size_t n_iq);

/* Encode n_iq interleaved int16_t (I, Q) samples into dst.
 * Returns encoded byte length, or 0 on invalid arguments/insufficient capacity.
 * - CS16: exact 4 * n_iq bytes.
 * - BLOCK_BP: 100% bit-exact lossless (NEON-accelerated on ARMv7). Each block of
 *   up to 64 complex samples (128 int16_t) has a 1-byte header (tz << 5) | k
 *   where tz in 0..7 is common trailing zeros stripped and k in 0..16 is signed
 *   bit width of the right-shifted samples.
 * - PACK12: fixed 3 * n_iq bytes, packing (I >> 4, Q >> 4) as signed 12-bit. */
size_t kc_usb2_iq_encode(uint32_t codec, const int16_t *src, size_t n_iq, uint8_t *dst,
                         size_t dst_cap);

/* Decode encoded payload back into n_iq interleaved int16_t (I, Q) samples.
 * Returns 0 on success or negative errno (-EINVAL, -EBADMSG, -ENOSPC). */
int kc_usb2_iq_decode(uint32_t codec, const uint8_t *src, size_t src_len, int16_t *dst,
                      size_t n_iq);

#endif
