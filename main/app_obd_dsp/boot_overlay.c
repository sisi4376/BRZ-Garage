#include "boot_overlay.h"
#include "boot_overlay_store.h"
#include "esp_heap_caps.h"
#include "esp_jpeg_dec.h"
#include "freertos/FreeRTOS.h"
#include "freertos/task.h"
#include "lvgl.h"
#include <stdatomic.h>

#define PSRAM_CAPS (MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT)
#define MAX_PANEL_SIDE 466u
#define FIRST_FRAME_TIMEOUT_MS 750u
#define STOP_DECODER UINT32_MAX

_Static_assert(LV_COLOR_DEPTH == 16, "Boot images require RGB565");

bool boot_overlay_decode(const uint8_t *data, size_t len, void *out_rgb565)
{
    if (!data || len < 4 || len > BOOT_OVERLAY_FRAME_MAX ||
        data[0] != 0xff || data[1] != 0xd8 || data[len - 2] != 0xff || data[len - 1] != 0xd9 ||
        !out_rgb565 || ((uintptr_t)out_rgb565 & 15u)) return false;

    jpeg_dec_config_t cfg = DEFAULT_JPEG_DEC_CONFIG();
    cfg.output_type = LV_COLOR_16_SWAP ? JPEG_PIXEL_FORMAT_RGB565_BE : JPEG_PIXEL_FORMAT_RGB565_LE;
    jpeg_dec_handle_t decoder = NULL;
    if (jpeg_dec_open(&cfg, &decoder) != JPEG_ERR_OK) return false;
    jpeg_dec_io_t io = { .inbuf = (uint8_t *)data, .inbuf_len = (int)len };
    jpeg_dec_header_info_t header = {0};
    bool valid = jpeg_dec_parse_header(decoder, &io, &header) == JPEG_ERR_OK &&
                 header.width == BOOT_OVERLAY_SIDE && header.height == BOOT_OVERLAY_SIDE;
    io.outbuf = out_rgb565;
    bool decoded = valid && jpeg_dec_process(decoder, &io) == JPEG_ERR_OK;
    jpeg_dec_close(decoder);
    return decoded;
}

// LVGL asks for at most one frame ahead. The worker never touches the visible
// buffer or takes the UI mutex. Publishing a reply transfers the back buffer
// to LVGL until the next request, even when the display misses its deadline.
enum { DECODING, BUFFER_A, BUFFER_B, FINISHED };
static struct {
    TaskHandle_t worker;
    unsigned side;
    uint16_t *pixels[2];
    uint32_t duration_ms, frame_count;
    atomic_int reply;

    // Only touched in LVGL callbacks.
    lv_obj_t *image;
    lv_img_dsc_t frames[2];
    uint32_t started, requested;
    bool dismissed;
    void (*on_shown)(void);
} player;

// Both panels are larger than the encoded square. Expand backwards in place
// on the worker so LVGL only blits native pixels, including after a rotation.
static void expand_frame(uint16_t *pixels, unsigned side)
{
    uint16_t map[MAX_PANEL_SIDE];
    for (unsigned x = 0; x < side; ++x)
        map[x] = (x * BOOT_OVERLAY_SIDE + BOOT_OVERLAY_SIDE / 2) / side;
    for (unsigned y = side; y-- > 0;) {
        uint16_t *row = pixels + map[y] * BOOT_OVERLAY_SIDE;
        for (unsigned x = side; x-- > 0;) pixels[y * side + x] = row[map[x]];
    }
}

static void decode_worker(void *arg)
{
    (void)arg;
    boot_overlay_info_t *info = heap_caps_malloc(sizeof(*info), PSRAM_CAPS);
    uint8_t *jpeg = heap_caps_malloc(BOOT_OVERLAY_FRAME_MAX, PSRAM_CAPS);
    size_t bytes = player.side * player.side * sizeof(uint16_t);
    if (!info || !jpeg || !boot_overlay_open(info)) goto done;
    player.duration_ms = info->duration_ms;
    player.frame_count = info->frame_count;
    uint32_t index = 0;
    unsigned back = 0;
    while (index < info->frame_count) {
        // The JPEG library also needs about 10 KiB of transient scratch.
        // Prefer dropping the entire overlay to exhausting radio/task memory.
        if (heap_caps_get_free_size(MALLOC_CAP_INTERNAL | MALLOC_CAP_8BIT) < 26 * 1024) break;
        if (!player.pixels[back])
            player.pixels[back] = heap_caps_aligned_alloc(16, bytes, PSRAM_CAPS);
        size_t len;
        if (!player.pixels[back] ||
            !boot_overlay_read_frame(info, index, jpeg, BOOT_OVERLAY_FRAME_MAX, &len) ||
            !boot_overlay_decode(jpeg, len, player.pixels[back])) break;
        expand_frame(player.pixels[back], player.side);
        atomic_store(&player.reply, back ? BUFFER_B : BUFFER_A);
        back ^= 1u;
        if (xTaskNotifyWait(0, UINT32_MAX, &index, portMAX_DELAY) != pdTRUE) break;
    }
done:
    heap_caps_free(jpeg);
    heap_caps_free(info);
    atomic_store(&player.reply, FINISHED);
    // The UI reaps this already-suspended task. Self-deleting a WithCaps
    // task would require allocating a temporary internal-RAM cleanup task.
    vTaskSuspend(NULL);
}

static void skip_pressed(lv_event_t *event)
{
    (void)event;
    player.dismissed = true;
    lv_indev_t *input = lv_indev_get_act();
    if (input) lv_indev_wait_release(input);
}

static void present_frame(unsigned front)
{
    lv_img_dsc_t *frame = &player.frames[front];
    frame->header.cf = LV_IMG_CF_TRUE_COLOR;
    frame->header.w = frame->header.h = player.side;
    frame->data = (const uint8_t *)player.pixels[front];
    frame->data_size = player.side * player.side * sizeof(uint16_t);
    if (!player.image) {
        player.image = lv_img_create(lv_layer_sys());
        lv_obj_add_flag(player.image, LV_OBJ_FLAG_CLICKABLE);
        lv_obj_add_event_cb(player.image, skip_pressed, LV_EVENT_PRESSED, NULL);
        player.started = lv_tick_get();
        player.on_shown();
    }
    lv_img_set_src(player.image, frame);
}

static void overlay_tick(lv_timer_t *timer)
{
    int reply = atomic_load(&player.reply);
    uint32_t elapsed = lv_tick_elaps(player.started);
    uint32_t limit = player.image ? player.duration_ms : FIRST_FRAME_TIMEOUT_MS;
    // Only a touch ends normal playback early. Underlying screen changes,
    // telemetry and alerts run independently of the presentation clock.
    if (reply == FINISHED || player.dismissed || elapsed >= limit) {
        if (player.image) {
            lv_obj_del(player.image);
            player.image = NULL;
        }
        if (reply != FINISHED) {
            player.dismissed = true;
            xTaskNotify(player.worker, STOP_DECODER, eSetValueWithOverwrite);
        } else if (eTaskGetState(player.worker) == eSuspended) {
            vTaskDeleteWithCaps(player.worker);
            for (unsigned i = 0; i < 2; ++i) {
                lv_img_cache_invalidate_src(&player.frames[i]);
                heap_caps_free(player.pixels[i]);
            }
            boot_overlay_close();
            lv_timer_del(timer);
        }
        return;
    }
    if (reply == DECODING || elapsed < player.requested * BOOT_OVERLAY_FRAME_MS) return;
    if (!player.image) elapsed = 0;
    present_frame(reply == BUFFER_A ? 0 : 1);
    // Drop missed frames, never run a catch-up loop or extend playback.
    player.requested = elapsed / BOOT_OVERLAY_FRAME_MS + 1;
    atomic_store(&player.reply, DECODING);
    if (player.requested < player.frame_count)
        xTaskNotify(player.worker, player.requested, eSetValueWithOverwrite);
}

void boot_overlay_start(void (*on_shown)(void))
{
    player.side = lv_disp_get_hor_res(NULL);
    if (player.side < BOOT_OVERLAY_SIDE || player.side > MAX_PANEL_SIDE ||
        player.side != (unsigned)lv_disp_get_ver_res(NULL)) {
        boot_overlay_close();
        return;
    }
    player.started = lv_tick_get();
    player.on_shown = on_shown;
    lv_timer_t *timer = lv_timer_create(overlay_tick, 20, NULL);
    if (!timer || xTaskCreateWithCaps(decode_worker, "boot_jpeg", 8192, NULL,
                                     tskIDLE_PRIORITY, &player.worker, PSRAM_CAPS) != pdPASS) {
        if (timer) lv_timer_del(timer);
        boot_overlay_close();
    }
}
