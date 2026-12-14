// Single-threaded, deterministic handoff at the worker's only wait point.
#include <assert.h>
#include <stdlib.h>
#include <string.h>
#include "app_obd_dsp/boot_overlay_store.h"

enum { MOVIE, STILL, TAP, FULL_MOVIE, EXPIRED, BAD_SIZE, BAD_FRAME, LOW_RAM, FAILED_TASK, FAILED_BUFFER };
static int scenario, allocations, closed, deleted, suspended, shown, draws, waiting, reaped;
static unsigned side, now, next, reads;
static const uint16_t *visible;

#define MALLOC_CAP_INTERNAL 1
#define MALLOC_CAP_SPIRAM 2
#define MALLOC_CAP_8BIT 4
#define heap_caps_get_free_size(caps) (scenario == LOW_RAM ? 2000 : 40000)
static void *heap_caps_malloc(size_t bytes, int caps) {
    assert(caps == (MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT));
    allocations++;
    return malloc(bytes);
}
static void *heap_caps_aligned_alloc(int n, size_t bytes, int caps) {
    assert(n == 16 && bytes == side * side * 2);
    if (scenario == FAILED_BUFFER) return NULL;
    void *mem = heap_caps_malloc(bytes, caps);
    assert(((uintptr_t)mem & 15) == 0);
    return mem;
}
static void heap_caps_free(void *mem) {
    if (mem) { assert(mem != visible); --allocations; free(mem); }
}
bool boot_overlay_open(boot_overlay_info_t *info) {
    info->frame_count = scenario == STILL ? 1 : 100;
    info->duration_ms = scenario == STILL ? 2000 : 10000;
    return true;
}
bool boot_overlay_read_frame(const boot_overlay_info_t *info, uint32_t index,
                             uint8_t *dst, size_t cap, size_t *len) {
    assert(!closed && index < info->frame_count && cap == BOOT_OVERLAY_FRAME_MAX);
    reads++;
    if (scenario == BAD_FRAME && index == 1) return false;
    memcpy(dst, (uint8_t[]){0xff,0xd8,index,0xff,0xd9}, 5);
    *len = 5;
    return true;
}
void boot_overlay_close(void) { closed++; }

typedef struct { int output_type; } jpeg_dec_config_t;
typedef struct { uint8_t *inbuf, *outbuf; int inbuf_len; } jpeg_dec_io_t;
typedef struct { unsigned width, height; } jpeg_dec_header_info_t;
typedef void *jpeg_dec_handle_t;
enum { JPEG_ERR_OK, JPEG_PIXEL_FORMAT_RGB565_BE, JPEG_PIXEL_FORMAT_RGB565_LE };
#define DEFAULT_JPEG_DEC_CONFIG() {0}
#define jpeg_dec_open(cfg,d) (assert((cfg)->output_type == JPEG_PIXEL_FORMAT_RGB565_BE), 0)
#define jpeg_dec_close(d) ((void)(d))
#define jpeg_dec_parse_header(d,io,h) ((h)->width = 320, (h)->height = scenario == BAD_SIZE ? 321 : 320, 0)
static int jpeg_dec_process(jpeg_dec_handle_t decoder, jpeg_dec_io_t *io) {
    (void)decoder;
    assert((const void *)io->outbuf != visible && io->inbuf_len == 5);
    for (unsigned i = 0; i < 320*320; ++i) ((uint16_t *)io->outbuf)[i] = i + io->inbuf[2];
    return 0;
}

typedef int lv_obj_t, lv_timer_t, lv_event_t, lv_indev_t, TaskHandle_t;
typedef struct { struct { unsigned w,h,cf; } header; const uint8_t *data; size_t data_size; } lv_img_dsc_t;
static void (*tick)(lv_timer_t *);
static void (*press)(lv_event_t *);
static void (*worker)(void *);
#define LV_COLOR_DEPTH 16
#define LV_COLOR_16_SWAP 1
#define LV_IMG_CF_TRUE_COLOR 1
#define lv_tick_get() now
#define lv_tick_elaps(t) (now - (t))
#define lv_disp_get_hor_res(d) side
#define lv_disp_get_ver_res(d) side
#define lv_timer_create(cb,period,data) (tick=(cb), &deleted)
#define lv_timer_del(t) (++*(t))
#define lv_img_create(parent) (&draws)
#define lv_obj_add_flag(o,f) ((void)0)
#define lv_obj_add_event_cb(o,f,event,data) (press = (f))
#define lv_indev_get_act() (&waiting)
#define lv_indev_wait_release(input) (++*(input))
#define lv_obj_del(obj) (visible = NULL)
#define lv_img_cache_invalidate_src(src) ((void)0)
static void lv_img_set_src(lv_obj_t *obj, lv_img_dsc_t *frame) {
    assert(!closed && shown == 1 && frame->header.w == side && frame->header.h == side);
    assert(frame->data_size == side*side*2 && (const void *)frame->data != visible);
    visible = (const uint16_t *)frame->data;
    for (unsigned y = 0; y < side; ++y)
        for (unsigned x = 0; x < side; ++x)
            assert(visible[y*side+x] == (uint16_t)(((y*320+160)/side)*320 + (x*320+160)/side + visible[0]));
    ++*obj;
}
#define pdPASS 1
#define pdTRUE 1
#define tskIDLE_PRIORITY 0
#define xTaskCreateWithCaps(fn,n,s,arg,prio,h,caps) (assert((prio)==0 && (caps)==6), worker=(fn), scenario!=FAILED_TASK)
#define xTaskNotify(task,index,mode) (next = (index))
#define xTaskNotifyWait(a,b,p,t) handoff(p)
#define vTaskSuspend(t) (suspended = 1)
#define eSuspended 1
#define eTaskGetState(t) suspended
#define vTaskDeleteWithCaps(t) (reaped++)
static int handoff(uint32_t *index);
#include "app_obd_dsp/boot_overlay.c"

static void shown_cb(void) { ++shown; }
static int handoff(uint32_t *index) {
    assert(!deleted && !closed && draws <= 100);
    next = 0;
    if (scenario == EXPIRED) now += 750;
    if (draws == 1 && scenario == TAP) press(NULL);
    if (scenario == FULL_MOVIE) {
        // An active data page must not take ownership of the system layer.
        now = player.started + draws * 100;
    }
    if (scenario == MOVIE) {
        // An overloaded UI has missed 6.5 seconds. No catch-up loop.
        const unsigned offsets[] = {0, 100, 6700, 6800, 10000};
        assert(draws < 5);
        now = player.started + offsets[draws];
    }
    tick(&deleted);
    if (scenario == FULL_MOVIE) {
        assert(visible && visible[0] == draws - 1);
        if (draws == 100) {
            assert(next == 0 && reads == 100);
            now = player.started + 9999;
            tick(&deleted);
            assert(visible && next == 0);
            ++now;
            tick(&deleted);
            assert(!visible && next == STOP_DECODER);
        } else assert(next == draws);
    }
    if (scenario == STILL) {
        now += 1999; tick(&deleted);
        assert(visible && draws == 1 && next == 0);
        ++now; tick(&deleted);
    }
    if (scenario == MOVIE && draws == 3) assert(next == 68);
    assert(next && !closed && !deleted && !reaped);
    *index = next;
    return pdTRUE;
}
int main(void) {
    for (side = 360; side <= 466; side += 106) {
        for (scenario = MOVIE; scenario <= FAILED_BUFFER; ++scenario) {
            memset(&player, 0, sizeof player);
            now = UINT32_MAX - 50; // exercise the LVGL millisecond counter wrapping
            closed = deleted = suspended = shown = draws = waiting = reaped = reads = 0;
            boot_overlay_start(shown_cb);
            assert(!shown && !reads);
            if (scenario != FAILED_TASK) {
                worker(NULL);
                assert(suspended && !closed);
                tick(&deleted);
                assert(reaped == 1);
            }
            assert(!allocations && !visible && closed == 1 && deleted == 1);
            assert(waiting == (scenario == TAP));
            assert(draws == (scenario == FULL_MOVIE ? 100 : scenario == MOVIE ? 4 : scenario == STILL || scenario == TAP ||
                              scenario == BAD_FRAME ? 1 : 0));
        }
    }
    return 0;
}
