/**
 * @file usb2_link_protocol.h
 * @module common/include/protocol
 * @brief KTOS cross-process and host binary protocol definitions (usb2_link_protocol interface)
 * @author Mfweb <h@i2s.io>
 * @date 2026-12-02
 */

#ifndef KC908_USB2_LINK_PROTOCOL_H
#define KC908_USB2_LINK_PROTOCOL_H

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

/* ============================================================================
 * KTOS USB 2.0 High-Speed FunctionFS Bulk Link (Control/MCP + Dedicated IQ)
 *
 * Single vendor-specific USB interface with 3 Bulk endpoints in fixed
 * interface-descriptor order:
 *   - 1st Bulk IN  (ep1, logical 0x81): Control / MCP / Image / IQ replies
 *   - 1st Bulk OUT (ep2, logical 0x02): Control / MCP / Image / IQ requests
 *   - 2nd Bulk IN  (ep3, logical 0x83): Dedicated continuous IQ Bulk IN stream
 *
 * Note: In composite gadgets (Mass Storage + FunctionFS, or Debug RNDIS +
 * Mass Storage + FunctionFS), Linux usb_ep_autoconfig dynamically reassigns
 * physical bEndpointAddress numbers while preserving descriptor order. Hosts
 * (Windows WinUSB, Android UsbInterface.getEndpoint, libusb) MUST match the
 * three Bulk endpoints by descriptor order & direction, not hardcoded numbers.
 *
 * All wire and IPC structures use fixed-width little-endian integer types
 * only (no off_t, time_t, size_t, or struct stat).
 * ============================================================================ */

#define KC_USB2_INTERFACE_CLASS 0xFFu
#define KC_USB2_INTERFACE_SUBCLASS 0x90u
#define KC_USB2_INTERFACE_PROTOCOL 0x08u
#define KC_USB2_INTERFACE_NAME "KC908 USB2 MCP+IQ"
#define KC_USB2_WINUSB_GUID "{908F5001-4B43-4951-B200-4B544F533134}"

#define KC_USB2_EP_CTRL_IN 0x81u
#define KC_USB2_EP_CTRL_OUT 0x02u
#define KC_USB2_EP_IQ_IN 0x83u

#define KC_USB2_FFS_MOUNT "/run/ktos/usb2/ffs"
#define KC_USB2_RUN_DIR "/run/ktos/usb2"
#define KC_USB2_IQ_SHM_PATH "/run/ktos/usb2/iq.ring"
#define KC_USB2_SCREEN_SHM_PATH "/run/ktos/usb2/screen.shm"
#define KC_USB2_NET_SOCKET "/run/ktos/usb2/net.sock"
#define KC_USB2_IQ_CTRL_SOCKET "/run/ktos/system/usb2-iq.sock"
#define KC_USB2_AGENT_SOCKET "/run/ktos/ui/control.sock"

#define KC_USB2_CTRL_MAGIC UINT32_C(0x3132554B) /* 'KU21' */
#define KC_USB2_CTRL_VERSION 1u
#define KC_USB2_CTRL_MAX_PAYLOAD 65536u
#define KC_USB2_KEEPALIVE_TIMEOUT_MS 3000u

#define KC_USB2_IQ_FRAME_MAGIC UINT32_C(0x3151494B)     /* 'KIQ1' */
#define KC_USB2_DEMOD_FRAME_MAGIC UINT32_C(0x314D444B)  /* 'KDM1' */
#define KC_USB2_SCREEN_FRAME_MAGIC UINT32_C(0x3143534B) /* 'KSC1' */
#define KC_USB2_IQ_IPC_MAGIC UINT32_C(0x31504955)       /* 'UIP1' */
#define KC_USB2_NET_IPC_MAGIC UINT32_C(0x31544E55)      /* 'UNT1' */

#define KC_USB2_NET_HOST_TIMEOUT_MS 4000u
#define KC_USB2_NET_MAX_URL_BYTES 2048u
#define KC_USB2_NET_MAX_HEADERS_BYTES 8192u
#define KC_USB2_NET_MAX_INLINE_BODY 32768u
#define KC_USB2_NET_MAX_CHUNK_BYTES 49152u
#define KC_USB2_NET_MAX_DETAIL_BYTES 256u
#define KC_USB2_NET_RING_BYTES 65536u

#define KC_USB2_SCREEN_WIDTH 800u
#define KC_USB2_SCREEN_HEIGHT 480u
#define KC_USB2_SCREEN_CHUNK_MAX_PAYLOAD 32768u
#define KC_USB2_SCREEN_DEFAULT_FPS 30u
#define KC_USB2_SCREEN_MAX_FPS 60u

/* Bandwidth safety budget:
 * KC908 USB 2.0 Bulk IN AIO saturates at ~40.4 MiB/s (42.4 MB/s).
 * Reserving >40% wire headroom keeps MCP RPCs, UI updates, Mass Storage, and
 * debug RNDIS responsive and prevents DMA/USB starvation. */
#define KC_USB2_WIRE_BUDGET_BPS UINT32_C(25000000)       /* 25.0 MB/s (23.84 MiB/s) */
#define KC_USB2_IQ_MIN_RATE_HZ UINT32_C(2500)            /* 40 MHz / 16384 = 2441 Hz */
#define KC_USB2_IQ_MAX_RATE_CS16_HZ UINT32_C(6000000)    /* 6.0 MSPS * 4 B = 24.0 MB/s */
#define KC_USB2_IQ_MAX_RATE_BP_WIDE_HZ UINT32_C(6000000) /* 6.0 MSPS worst-case 24.1 MB/s */
#define KC_USB2_IQ_MAX_RATE_BP_TAP_HZ UINT32_C(5000000)  /* 40 MHz / 8 = 5.0 MSPS */
#define KC_USB2_IQ_MAX_RATE_PACK12_HZ UINT32_C(8000000)  /* 8.0 MSPS * 3 B = 24.0 MB/s */

/* Block size for NEON Block-BitPack codec and SHM IQ ring geometry. */
#define KC_USB2_IQ_BP_BLOCK_SAMPLES 64u
#define KC_USB2_IQ_CHUNK_SAMPLES 8000u /* 4 * KC_DEMOD_SAMPLES (2000) = 32000 B CS16 */
#define KC_USB2_IQ_RING_SLOTS 128u     /* 128 * 8000 = 1,024,000 IQ samples (~4.1 MiB) */

enum kc_usb2_opcode {
    KC_USB2_OP_PING = 0x01u,
    KC_USB2_OP_AGENT = 0x02u,
    KC_USB2_OP_IMAGE = 0x03u,
    KC_USB2_OP_IQ_START = 0x10u,
    KC_USB2_OP_IQ_STOP = 0x11u,
    KC_USB2_OP_IQ_STATUS = 0x12u,
    KC_USB2_OP_IQ_TUNE = 0x13u,
    KC_USB2_OP_DEMOD_START = 0x20u,
    KC_USB2_OP_DEMOD_STOP = 0x21u,
    KC_USB2_OP_DEMOD_STATUS = 0x22u,
    KC_USB2_OP_DEMOD_PULL = 0x23u,
    KC_USB2_OP_SCREEN_START = 0x30u,
    KC_USB2_OP_SCREEN_STOP = 0x31u,
    KC_USB2_OP_SCREEN_STATUS = 0x32u,
    KC_USB2_OP_SCREEN_KEYFRAME = 0x33u,
    KC_USB2_OP_TOUCH_INPUT = 0x34u,
    KC_USB2_OP_KEY_INPUT = 0x35u,
    KC_USB2_OP_NET_POLL = 0x40u,
    KC_USB2_OP_NET_REQ_BODY = 0x41u,
    KC_USB2_OP_NET_RESP_HEAD = 0x42u,
    KC_USB2_OP_NET_RESP_DATA = 0x43u,
    KC_USB2_OP_NET_FINISH = 0x44u,
    KC_USB2_OP_NET_STATUS = 0x45u,
};

enum kc_usb2_screen_pixfmt {
    KC_USB2_SCREEN_FMT_RGB565 = 1u, /* 16-bit LE RGB565 (R5:G6:B5) */
};

enum kc_usb2_screen_codec {
    KC_USB2_SCREEN_CODEC_RAW = 0u,   /* Uncompressed pixels */
    KC_USB2_SCREEN_CODEC_RLE16 = 1u, /* Extended PackBits RLE16 (falls back to RAW if larger) */
};

enum kc_usb2_touch_action {
    KC_USB2_TOUCH_CLICK = 0u, /* Atomic press + release at (x, y) */
    KC_USB2_TOUCH_DOWN = 1u,  /* Pointer press at (x, y) */
    KC_USB2_TOUCH_MOVE = 2u,  /* Pointer move while pressed at (x, y) */
    KC_USB2_TOUCH_UP = 3u,    /* Pointer release at (x, y) */
};

enum kc_usb2_key_action {
    KC_USB2_KEY_ACTION_TAP = 0u,    /* Short key press (base 0x01..0x67 or 0x80xx) */
    KC_USB2_KEY_ACTION_LONG = 1u,   /* Long press event (0x40xx) */
    KC_USB2_KEY_ACTION_REPEAT = 2u, /* Auto-repeat event (0x20xx, delta=repeat count 0..30) */
    KC_USB2_KEY_ACTION_KNOB = 3u,   /* Rotary encoder turn (code=0..2, delta=-1000..1000) */
    KC_USB2_KEY_ACTION_PTT = 4u,    /* PTT press/release (delta!=0 press, 0 release) */
    KC_USB2_KEY_ACTION_RAW = 5u,    /* Raw 16-bit KC908 event code (0x80xx/0x40xx/0x20xx/0x7f1c) */
};

#define KC_USB2_KEY_MOD_SHIFT (1u << 0) /* Apply +32 SHIFT offset to unshifted base key */

/* kc_usb2_screen_config.flags */
#define KC_USB2_SCREEN_FLAG_DIRTY_RECT (1u << 0) /* Transmit minimal changed rectangle */

/* kc_usb2_screen_chunk_hdr.flags (bit 3 aligns with KC_USB2_FRAME_FLAG_PADDED4) */
#define KC_USB2_SCREEN_CHUNK_KEYFRAME (1u << 0)
#define KC_USB2_SCREEN_CHUNK_PADDED4 (1u << 3)

enum kc_usb2_iq_mode {
    KC_USB2_IQ_MODE_TAP = 0u,      /* Non-intrusive tap of active receiver IQ */
    KC_USB2_IQ_MODE_WIDEBAND = 1u, /* Exclusive RF wideband IQ via KC_DMA_DEMOD */
    KC_USB2_IQ_MODE_TEST = 2u,     /* Deterministic paced test pattern (no RF lock) */
    KC_USB2_IQ_MODE_DEMOD = 3u,    /* Non-intrusive tap of built-in demodulator PCM output */
};

enum kc_usb2_iq_codec {
    KC_USB2_IQ_CODEC_CS16 = 0u,     /* Raw little-endian int16_t I,Q (4 B/sample) */
    KC_USB2_IQ_CODEC_BLOCK_BP = 1u, /* Lossless NEON Block-BitPack B=64 (16-bit exact) */
    KC_USB2_IQ_CODEC_PACK12 = 2u,   /* Fixed 3 B/sample top-12-bit Q12 (exact for 12-bit raw) */
    KC_USB2_IQ_CODEC_PCM16 = 3u,    /* Signed 16-bit LE demodulated PCM (mono or stereo L,R) */
};

enum kc_usb2_iq_state {
    KC_USB2_IQ_STATE_IDLE = 0u,
    KC_USB2_IQ_STATE_LOCKING = 1u,
    KC_USB2_IQ_STATE_STREAMING = 2u,
    KC_USB2_IQ_STATE_WAITING_RX = 3u,
    KC_USB2_IQ_STATE_FAULT = 4u,
};

/* kc_usb2_iq_config.flags */
#define KC_USB2_IQ_FLAG_CLAMP_RATE (1u << 0) /* Clamp rate to codec ceiling instead of -ERANGE */
#define KC_USB2_IQ_FLAG_HF_FILTER (1u << 1)  /* Enable HF front-end filter when applicable */
#define KC_USB2_DEMOD_CFG_GATE_SQUELCH (1u << 2) /* Zero PCM while receiver squelch is closed */
#define KC_USB2_DEMOD_CFG_MONO (1u << 3)         /* Force mono output in MODE_DEMOD */
#define KC_USB2_DEMOD_CFG_STEREO (1u << 4)       /* Force stereo output in MODE_DEMOD */

/* kc_usb2_iq_frame_hdr.flags */
#define KC_USB2_FRAME_FLAG_DISCONTINUITY (1u << 0) /* Samples dropped before this frame */
#define KC_USB2_FRAME_FLAG_RETUNED (1u << 1)       /* Center frequency/gain changed */
#define KC_USB2_FRAME_FLAG_TEST_PATTERN (1u << 2)  /* Deterministic test signal */
#define KC_USB2_FRAME_FLAG_PADDED4 (1u << 3)       /* 4 trailing pad bytes to ensure short pkt */
#define KC_USB2_FRAME_FLAG_OVERLOAD (1u << 4)      /* ADC/RF overload observed */

/* kc_usb2_demod_frame_hdr.flags (keeps bit 0 DISCONTINUITY and bit 3 PADDED4 aligned) */
#define KC_USB2_DEMOD_FLAG_SQUELCH_OPEN (1u << 1)
#define KC_USB2_DEMOD_FLAG_STEREO_LOCKED (1u << 2)
#define KC_USB2_DEMOD_FLAG_MUTED (1u << 4)
#define KC_USB2_DEMOD_FLAG_STEREO_ACTIVE (1u << 5)

/* 24-byte control channel header (EP2 OUT request / EP1 IN reply). */
typedef struct {
    uint32_t magic;
    uint16_t version;
    uint16_t opcode;
    uint32_t seq;
    uint32_t payload_len;
    int32_t status;
    uint32_t crc32;
} kc_usb2_ctrl_hdr;

/* 48-byte IQ start configuration (KC_USB2_OP_IQ_START request payload). */
typedef struct {
    uint32_t version;        /* KC_USB2_CTRL_VERSION */
    uint32_t mode;           /* kc_usb2_iq_mode */
    uint64_t center_freq_hz; /* RF center frequency in Hz (ignored in TAP/TEST if 0) */
    uint32_t sample_rate_hz; /* Requested rate in Hz (0 in TAP = follow active receiver) */
    uint32_t codec;          /* kc_usb2_iq_codec */
    uint32_t port;           /* 0 = auto, 1 = P1, 2 = P2 */
    uint32_t attenuation_db; /* 0..30 dB */
    uint32_t amplifier;      /* 0 or 1 */
    uint32_t if_gain_db;     /* 0..30 dB */
    uint32_t flags;          /* KC_USB2_IQ_FLAG_* */
    uint32_t reserved;
} kc_usb2_iq_config;

/* 32-byte live retune request (KC_USB2_OP_IQ_TUNE request payload). */
typedef struct {
    uint32_t version;        /* KC_USB2_CTRL_VERSION */
    uint32_t flags;          /* bit0: update freq, bit1: update gain */
    uint64_t center_freq_hz; /* New center frequency in Hz */
    uint32_t attenuation_db; /* 0..30 dB */
    uint32_t amplifier;      /* 0 or 1 */
    uint32_t if_gain_db;     /* 0..30 dB */
    uint32_t reserved;
} kc_usb2_iq_tune;

#define KC_USB2_TUNE_FREQ (1u << 0)
#define KC_USB2_TUNE_GAIN (1u << 1)

/* 96-byte IQ status snapshot (returned by IQ_START / IQ_STOP / IQ_STATUS / IQ_TUNE). */
typedef struct {
    uint32_t version;
    uint32_t state;           /* kc_usb2_iq_state */
    uint32_t mode;            /* kc_usb2_iq_mode */
    uint32_t codec;           /* kc_usb2_iq_codec */
    uint64_t center_freq_hz;  /* Active RF center frequency in Hz */
    uint32_t sample_rate_hz;  /* Granted / active sample rate in Hz */
    uint32_t max_rate_hz;     /* Safety ceiling for active mode+codec */
    uint32_t wire_budget_bps; /* Safety wire budget ceiling (25,000,000 B/s) */
    uint32_t wire_bps;        /* Live measured USB Bulk IN bytes/sec */
    uint32_t port;            /* Active RF port (1 or 2, 0 if test/idle) */
    uint32_t decimation;      /* Active FPGA decimation (1 or even 8..16384) */
    uint32_t attenuation_db;
    uint32_t amplifier;
    uint32_t if_gain_db;
    int32_t last_error;      /* 0 or negative errno */
    uint64_t frames_sent;    /* Total IQ frames sent on EP3 IN */
    uint64_t samples_sent;   /* Total complex IQ samples sent */
    uint64_t bytes_sent;     /* Total compressed wire bytes sent */
    uint64_t dropped_frames; /* Frames dropped due to backpressure or DMA skip */
} kc_usb2_iq_status;

/* 32-byte per-frame header on EP3 IN (each USB Bulk transfer = 1 complete frame).
 * If (32 + payload_bytes) % 512 == 0, 4 zero pad bytes are appended and
 * KC_USB2_FRAME_FLAG_PADDED4 is set so every USB transfer ends on a short packet. */
typedef struct {
    uint32_t magic;          /* KC_USB2_IQ_FRAME_MAGIC */
    uint32_t seq;            /* Monotonic frame sequence */
    uint64_t center_freq_hz; /* Center frequency at capture time */
    uint32_t sample_rate_hz; /* Sample rate at capture time */
    uint16_t sample_count;   /* Complex IQ samples in this frame */
    uint8_t codec;           /* kc_usb2_iq_codec */
    uint8_t flags;           /* KC_USB2_FRAME_FLAG_* */
    uint32_t payload_bytes;  /* Exact encoded payload bytes (excludes 4-byte pad) */
    uint32_t dropped_total;  /* Cumulative dropped frames up to this frame */
} kc_usb2_iq_frame_hdr;

/* 32-byte per-frame header on EP3 IN for built-in demodulator PCM streaming
 * (KC_USB2_IQ_MODE_DEMOD). Uses the same 4-byte short-packet padding rule as IQ frames. */
typedef struct {
    uint32_t magic;           /* KC_USB2_DEMOD_FRAME_MAGIC ('KDM1') */
    uint32_t seq;             /* Monotonic audio frame sequence */
    uint64_t center_freq_hz;  /* Tuned RF frequency in Hz */
    uint32_t sample_rate_hz;  /* Audio sample rate (32000 / 16000 / 8000) */
    uint16_t frame_count;     /* Audio frames (samples per channel) in payload */
    uint8_t demod_mode;       /* enum kc_demod_mode_id (1=FM, 2=AM, ...) */
    uint8_t channels;         /* 1=mono, 2=interleaved stereo L, R */
    uint8_t flags;            /* KC_USB2_FRAME_FLAG_* / KC_USB2_DEMOD_FLAG_* */
    uint8_t stereo_blend_pct; /* 0..100 */
    int16_t field_dbm_x10;    /* Calibrated field strength in 0.1 dBm (-32768=invalid) */
    uint32_t payload_bytes;   /* frame_count * channels * 2 (excludes 4-byte pad) */
} kc_usb2_demod_frame_hdr;

/* 24-byte screen mirror configuration (KC_USB2_OP_SCREEN_START request payload). */
typedef struct {
    uint32_t version;  /* KC_USB2_CTRL_VERSION */
    uint32_t pixfmt;   /* kc_usb2_screen_pixfmt (0 = default RGB565) */
    uint32_t codec;    /* kc_usb2_screen_codec (RAW or RLE16) */
    uint32_t max_fps;  /* 1..60 (0 = default 30) */
    uint32_t flags;    /* KC_USB2_SCREEN_FLAG_* */
    uint32_t reserved; /* Must be 0 */
} kc_usb2_screen_config;

/* 88-byte screen mirror telemetry (returned by SCREEN_START/STOP/STATUS/KEYFRAME). */
typedef struct {
    uint32_t version;
    uint32_t active;          /* 0=idle, 1=streaming */
    uint32_t width;           /* KC_USB2_SCREEN_WIDTH */
    uint32_t height;          /* KC_USB2_SCREEN_HEIGHT */
    uint32_t pixfmt;          /* Active kc_usb2_screen_pixfmt */
    uint32_t codec;           /* Requested kc_usb2_screen_codec */
    uint32_t max_fps;         /* Active FPS cap */
    uint32_t flags;           /* Active KC_USB2_SCREEN_FLAG_* */
    uint32_t wire_bps;        /* Live measured USB Bulk IN bytes/s for screen */
    uint32_t last_encode_us;  /* Last frame encode duration in microseconds */
    uint32_t last_raw_bytes;  /* Last frame uncompressed dirty-rect bytes */
    uint32_t last_wire_bytes; /* Last frame encoded payload bytes */
    uint64_t frames_sent;     /* Completed frames transmitted on EP3 IN */
    uint64_t frames_dropped;  /* UI frames coalesced while encoder/USB busy */
    uint64_t bytes_sent;      /* Cumulative wire bytes transmitted */
    uint64_t touch_events;    /* Total touch/pointer events dispatched */
    uint64_t key_events;      /* Total virtual key/knob/PTT events dispatched */
} kc_usb2_screen_status;

/* 32-byte per-chunk header on EP3 IN for screen mirroring ('KSC1').
 * Uses the same 4-byte short-packet padding rule when (32 + payload_bytes) % 512 == 0. */
typedef struct {
    uint32_t magic;       /* KC_USB2_SCREEN_FRAME_MAGIC ('KSC1') */
    uint32_t frame_seq;   /* Monotonic frame sequence number */
    uint16_t x;           /* Dirty rectangle left X (0..799) */
    uint16_t y;           /* Dirty rectangle top Y (0..479) */
    uint16_t width;       /* Dirty rectangle width (1..800) */
    uint16_t height;      /* Dirty rectangle height (1..480) */
    uint16_t chunk_idx;   /* 0 .. chunk_count - 1 */
    uint16_t chunk_count; /* Total chunks comprising this frame (>= 1) */
    uint8_t pixfmt;       /* kc_usb2_screen_pixfmt */
    uint8_t codec;        /* Actual codec used for this frame (RAW or RLE16) */
    uint8_t flags;        /* KC_USB2_SCREEN_CHUNK_* */
    uint8_t reserved;
    uint32_t frame_bytes;   /* Total encoded payload bytes of this frame */
    uint32_t payload_bytes; /* Encoded payload bytes in this chunk (excludes pad) */
} kc_usb2_screen_chunk_hdr;

/* 16-byte touch/pointer injection request (KC_USB2_OP_TOUCH_INPUT payload). */
typedef struct {
    uint32_t version; /* KC_USB2_CTRL_VERSION */
    uint16_t x;       /* 0..799 */
    uint16_t y;       /* 0..479 */
    uint8_t action;   /* kc_usb2_touch_action */
    uint8_t reserved[7];
} kc_usb2_touch_event;

/* 16-byte virtual keyboard / rotary knob / PTT injection request (KC_USB2_OP_KEY_INPUT payload). */
typedef struct {
    uint32_t version; /* KC_USB2_CTRL_VERSION */
    uint16_t code;    /* KC908 key code (0x01..0x67, 0x80xx, 0x40xx, 0x20xx, 0x7f1c) or knob 0..2 */
    int16_t delta;    /* Knob delta (-1000..1000), repeat count (0..30), or PTT state (0/1) */
    uint8_t action;   /* kc_usb2_key_action */
    uint8_t modifiers; /* KC_USB2_KEY_MOD_* */
    uint16_t reserved0;
    uint32_t reserved1;
} kc_usb2_key_event;

/* Local Unix-socket IPC envelope between ktos-usb2-bridge and rx_service. */
typedef struct {
    uint32_t magic;  /* KC_USB2_IQ_IPC_MAGIC */
    uint32_t opcode; /* KC_USB2_OP_IQ_* or KC_USB2_OP_DEMOD_* */
    int32_t status;  /* 0 on request; 0 or -errno on reply */
    uint32_t bytes;  /* Payload bytes following header */
} kc_usb2_iq_ipc_hdr;

/* ============================================================================
 * USB2 Shared Network Relay Bridge (Device-initiated streaming HTTP(S) via Host)
 *
 * Host (Android SDK) polls EP2/EP1 via OP_NET_* without requiring the FN3 remote
 * control gate. KC908 originates requests (arbitrary http/https URL, method,
 * headers, optional streamed upload body); Host resolves DNS normally, executes
 * the HTTP(S) request, and streams response head + chunks back while honoring
 * KC908's advertised rx_window credit so large downloads never overflow RAM.
 * ============================================================================ */

enum kc_usb2_net_method {
    KC_USB2_HTTP_GET = 0u,
    KC_USB2_HTTP_POST = 1u,
    KC_USB2_HTTP_PUT = 2u,
    KC_USB2_HTTP_HEAD = 3u,
    KC_USB2_HTTP_DELETE = 4u,
    KC_USB2_HTTP_PATCH = 5u,
};

enum kc_usb2_net_action {
    KC_USB2_NET_ACT_NONE = 0u,   /* No pending outbound request */
    KC_USB2_NET_ACT_START = 1u,  /* Start request: req_meta + url + headers + inline body */
    KC_USB2_NET_ACT_CANCEL = 2u, /* Abort req_id immediately on host */
    KC_USB2_NET_ACT_WINDOW = 3u, /* Keep running; updated rx_window / tx_avail */
};

enum kc_usb2_net_state {
    KC_USB2_NET_STATE_IDLE = 0u,
    KC_USB2_NET_STATE_PENDING = 1u,
    KC_USB2_NET_STATE_ACTIVE = 2u,
    KC_USB2_NET_STATE_CANCELING = 3u,
};

enum kc_usb2_net_ipc_type {
    KC_USB2_NET_IPC_STATUS_REQ = 1u,
    KC_USB2_NET_IPC_STATUS_REP = 2u,
    KC_USB2_NET_IPC_HTTP_OPEN = 3u,
    KC_USB2_NET_IPC_HTTP_REQ_DATA = 4u,
    KC_USB2_NET_IPC_HTTP_RESP_HEAD = 5u,
    KC_USB2_NET_IPC_HTTP_RESP_DATA = 6u,
    KC_USB2_NET_IPC_HTTP_FINISH = 7u,
};

/* kc_usb2_net_poll_req.host_flags */
#define KC_USB2_NET_HOST_ONLINE (1u << 0)    /* Host currently has network access */
#define KC_USB2_NET_HOST_ALLOW_ANY (1u << 1) /* Host allows arbitrary http/https URLs */
#define KC_USB2_NET_HOST_STOPPING (1u << 2)  /* Host is closing bridge (go offline now) */

/* kc_usb2_net_poll_rep.flags */
#define KC_USB2_NET_POLL_TX_EOF (1u << 0) /* All request body bytes have been buffered */

/* kc_usb2_net_req_meta.flags */
#define KC_USB2_NET_REQ_FOLLOW_REDIRECTS (1u << 0)
#define KC_USB2_NET_REQ_BODY_STREAMED (1u << 1)
#define KC_USB2_NET_REQ_BODY_UNKNOWN_LEN (1u << 2)

/* kc_usb2_net_req_body_rep.flags */
#define KC_USB2_NET_BODY_EOF (1u << 0)
#define KC_USB2_NET_BODY_CANCELED (1u << 1)

/* kc_usb2_net_resp_head_req.flags */
#define KC_USB2_NET_RESP_HAS_LENGTH (1u << 0)
#define KC_USB2_NET_RESP_NO_BODY (1u << 1)

/* kc_usb2_net_resp_data_req.flags */
#define KC_USB2_NET_DATA_EOF (1u << 0)

/* kc_usb2_net_flow_rep.flags */
#define KC_USB2_NET_FLOW_CANCELED (1u << 0)

/* kc_usb2_net_ipc_hdr.flags (carried in status field for REQ_DATA/RESP_DATA) */
#define KC_USB2_NET_IPC_FLAG_EOF (1u << 0)

/* 16-byte OP_NET_POLL request (Host -> Device). */
typedef struct {
    uint32_t version;
    uint32_t host_flags;
    uint32_t max_chunk_bytes;
    uint32_t active_req_id;
} kc_usb2_net_poll_req;

/* 32-byte OP_NET_POLL reply header (Device -> Host; ACT_START appends req_meta+url+hdrs+body). */
typedef struct {
    uint32_t version;
    uint32_t action;
    uint32_t req_id;
    uint32_t flags;
    uint32_t rx_window;
    uint32_t tx_avail;
    uint32_t reserved0;
    uint32_t reserved1;
} kc_usb2_net_poll_rep;

/* 32-byte outbound HTTP request metadata (follows poll_rep on ACT_START and IPC_HTTP_OPEN). */
typedef struct {
    uint32_t method;
    uint32_t flags;
    uint32_t timeout_ms;
    uint32_t url_len;
    uint32_t headers_len;
    uint32_t inline_body_len;
    uint64_t body_total;
} kc_usb2_net_req_meta;

/* 24-byte OP_NET_REQ_BODY request (Host -> Device: pull streamed upload chunk). */
typedef struct {
    uint32_t version;
    uint32_t req_id;
    uint64_t offset;
    uint32_t max_bytes;
    uint32_t reserved;
} kc_usb2_net_req_body_req;

/* 24-byte OP_NET_REQ_BODY reply header (Device -> Host; data_len bytes follow). */
typedef struct {
    uint32_t version;
    uint32_t req_id;
    uint64_t offset;
    uint32_t data_len;
    uint32_t flags;
} kc_usb2_net_req_body_rep;

/* 32-byte OP_NET_RESP_HEAD request header (Host -> Device; headers_len bytes follow). */
typedef struct {
    uint32_t version;
    uint32_t req_id;
    uint32_t http_status;
    uint32_t flags;
    uint64_t content_length;
    uint32_t headers_len;
    uint32_t reserved;
} kc_usb2_net_resp_head_req;

/* 24-byte OP_NET_RESP_DATA request header (Host -> Device; data_len bytes follow). */
typedef struct {
    uint32_t version;
    uint32_t req_id;
    uint64_t offset;
    uint32_t data_len;
    uint32_t flags;
} kc_usb2_net_resp_data_req;

/* 24-byte flow-control reply (returned by RESP_HEAD, RESP_DATA, and FINISH). */
typedef struct {
    uint32_t version;
    uint32_t req_id;
    uint32_t rx_window;
    uint32_t flags;
    uint64_t rx_received;
} kc_usb2_net_flow_rep;

/* 32-byte OP_NET_FINISH request header (Host -> Device; detail_len UTF-8 bytes follow). */
typedef struct {
    uint32_t version;
    uint32_t req_id;
    int32_t error;
    uint32_t detail_len;
    uint64_t total_rx;
    uint64_t total_tx;
} kc_usb2_net_finish_req;

/* 64-byte OP_NET_STATUS / IPC_STATUS_REP snapshot. */
typedef struct {
    uint32_t version;
    uint32_t host_online;
    uint32_t host_flags;
    uint32_t active_req_id;
    uint32_t state;
    int32_t last_error;
    uint64_t requests_total;
    uint64_t requests_ok;
    uint64_t requests_failed;
    uint64_t tx_bytes_total;
    uint64_t rx_bytes_total;
} kc_usb2_net_status;

/* 16-byte local Unix-socket IPC envelope on KC_USB2_NET_SOCKET. */
typedef struct {
    uint32_t magic; /* KC_USB2_NET_IPC_MAGIC */
    uint32_t type;  /* kc_usb2_net_ipc_type */
    int32_t status; /* Flags or negative errno */
    uint32_t bytes; /* Payload bytes following header */
} kc_usb2_net_ipc_hdr;

_Static_assert(sizeof(kc_usb2_ctrl_hdr) == 24u, "kc_usb2_ctrl_hdr must be 24 bytes");
_Static_assert(sizeof(kc_usb2_iq_config) == 48u, "kc_usb2_iq_config must be 48 bytes");
_Static_assert(sizeof(kc_usb2_iq_tune) == 32u, "kc_usb2_iq_tune must be 32 bytes");
_Static_assert(sizeof(kc_usb2_iq_status) == 96u, "kc_usb2_iq_status must be 96 bytes");
_Static_assert(sizeof(kc_usb2_iq_frame_hdr) == 32u, "kc_usb2_iq_frame_hdr must be 32 bytes");
_Static_assert(sizeof(kc_usb2_demod_frame_hdr) == 32u, "kc_usb2_demod_frame_hdr must be 32 bytes");
_Static_assert(sizeof(kc_usb2_screen_config) == 24u, "kc_usb2_screen_config must be 24 bytes");
_Static_assert(sizeof(kc_usb2_screen_status) == 88u, "kc_usb2_screen_status must be 88 bytes");
_Static_assert(sizeof(kc_usb2_screen_chunk_hdr) == 32u,
               "kc_usb2_screen_chunk_hdr must be 32 bytes");
_Static_assert(sizeof(kc_usb2_touch_event) == 16u, "kc_usb2_touch_event must be 16 bytes");
_Static_assert(sizeof(kc_usb2_key_event) == 16u, "kc_usb2_key_event must be 16 bytes");
_Static_assert(sizeof(kc_usb2_iq_ipc_hdr) == 16u, "kc_usb2_iq_ipc_hdr must be 16 bytes");
_Static_assert(sizeof(kc_usb2_net_poll_req) == 16u, "kc_usb2_net_poll_req must be 16 bytes");
_Static_assert(sizeof(kc_usb2_net_poll_rep) == 32u, "kc_usb2_net_poll_rep must be 32 bytes");
_Static_assert(sizeof(kc_usb2_net_req_meta) == 32u, "kc_usb2_net_req_meta must be 32 bytes");
_Static_assert(sizeof(kc_usb2_net_req_body_req) == 24u,
               "kc_usb2_net_req_body_req must be 24 bytes");
_Static_assert(sizeof(kc_usb2_net_req_body_rep) == 24u,
               "kc_usb2_net_req_body_rep must be 24 bytes");
_Static_assert(sizeof(kc_usb2_net_resp_head_req) == 32u,
               "kc_usb2_net_resp_head_req must be 32 bytes");
_Static_assert(sizeof(kc_usb2_net_resp_data_req) == 24u,
               "kc_usb2_net_resp_data_req must be 24 bytes");
_Static_assert(sizeof(kc_usb2_net_flow_rep) == 24u, "kc_usb2_net_flow_rep must be 24 bytes");
_Static_assert(sizeof(kc_usb2_net_finish_req) == 32u, "kc_usb2_net_finish_req must be 32 bytes");
_Static_assert(sizeof(kc_usb2_net_status) == 64u, "kc_usb2_net_status must be 64 bytes");
_Static_assert(sizeof(kc_usb2_net_ipc_hdr) == 16u, "kc_usb2_net_ipc_hdr must be 16 bytes");

#ifdef __cplusplus
}
#endif

#endif
