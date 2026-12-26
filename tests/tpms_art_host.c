#include "media_flash_stubs.h"
#include "app_obd_dsp/tpms_art.c"
#include <assert.h>
#include <stdio.h>

static vehicle_profile_t profile = {.generation = BRZ_ZD8};
const vehicle_profile_t *vehicle_profile_get_active(void) { return &profile; }
static uint8_t image[TPMS_ART_BYTES];
static uint8_t begin[8] = {1,2,TPMS_ART_BYTES & 255,TPMS_ART_BYTES >> 8};
static uint8_t packet[244] = {2,2};

static void upload(int value, bool corrupt)
{
    memset(image, value, sizeof(image));
    uint32_t sum = crc(image, sizeof(image));
    memcpy(begin + 4, &sum, 4);
    if (corrupt) begin[5] ^= 1;
    assert(tpms_art_write(7, begin, sizeof(begin)));
    for (size_t i = 0; i < sizeof(image); i += 240) {
        packet[2] = i; packet[3] = i >> 8;
        size_t n = sizeof(image) - i;
        if (n > 240) n = 240;
        memcpy(packet + 4, image + i, n);
        assert(tpms_art_write(7, packet, 4+n));
    }
    if (committing) {
        uint8_t status[10];
        tpms_art_status(status, 244);
        assert(status[2] & 1);
        assert(!tpms_art_write(7, begin, sizeof(begin)));
        tpms_art_disconnect(7);
        commit_task(NULL);
        assert(!committing);
    }
}

static void restart(int expected)
{
    free(current);
    active = -1; saved = (record_t){0};
    ready = false;
    tpms_art_init();
    assert(ready && active >= 0);
    for (size_t i = 0; i < sizeof(image); ++i) assert(current[i] == expected);
}

int main(void)
{
    memset(flash, 0xff, sizeof(flash));
    tpms_art_init();
    assert(ready && active == -1);
    assert(base + TPMS_ART_RESERVED + BOOT_OVERLAY_RESERVED == sizeof(flash));
    flash[base-1] = 42;
    flash[base+TPMS_ART_RESERVED] = 43;
    assert(!tpms_art_write(7, packet, 20));
    assert(tpms_art_write(7, begin, 8));
    assert(!tpms_art_write(8, packet, 20));
    assert(tpms_art_write(7, packet, 20));
    assert(!tpms_art_write(7, packet, 20));
    tpms_art_disconnect(7);
    packet[2] = 16;
    assert(!tpms_art_write(7, packet, 20));
    upload(1, true);
    assert(writes == 0 && active == -1);
    upload(1, false);
    assert(active == 0);
    int full = writes;
    upload(1, false);
    assert(writes == full);
    const uint8_t *pixels;
    assert(tpms_art_refresh(2, &pixels) && pixels[0] == 1);
    assert(!tpms_art_refresh(2, &pixels));
    profile.generation = BRZ_ZC6;
    assert(tpms_art_refresh(1, &pixels) && !pixels);
    uint8_t status[10];
    tpms_art_status(status, 20);
    assert(status[0] == 1 && status[1] == 1 && status[2] == 0 && status[8] == 20);
    assert(!tpms_art_write(7, begin, 8));
    profile.generation = BRZ_ZD8;
    for (int i = 1; i <= full; ++i) {
        fail_at = writes + i;
        upload(2, false);
        restart(1);
    }
    fail_at = 0;
    upload(2, false);
    restart(2);
    assert(active == 1);
    flash[base + TPMS_ART_SLOT + sizeof(record_t) + 50] ^= 1;
    restart(1);
    assert(active == 0);
    assert(flash[base-1] == 42 && flash[base+TPMS_ART_RESERVED] == 43);
    strcpy((char *)flash,"canvas_width=360\nbinary_size=6000000\n");
    int before = writes;
    upload(3, false);
    assert(writes == before);
    free(current);
    return 0;
}
