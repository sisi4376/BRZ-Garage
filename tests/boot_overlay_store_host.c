#include "media_flash_stubs.h"
#include "app_obd_dsp/boot_overlay_store.c"

bool boot_overlay_decode(const uint8_t *data, size_t len, void *out) {
    ++decodes;
    return out && len >= 5 && data[2] != 0xee;
}

static void reboot(int expected) {
    boot_overlay_close();
    s_selection = -1;
    reads = 0;
    boot_overlay_store_init();
    assert(boot_overlay_selection() == expected && reads == 2);
}

static uint8_t package[BOOT_OVERLAY_PACKAGE_MAX + 1];
static size_t make_package(int kind, uint32_t ms, uint32_t count, uint32_t bytes) {
    uint32_t hdr[] = {kind, ms, count, 320};
    memcpy(package, "BRZJ", 4);
    memcpy(package + 4, hdr, 16);
    size_t pos = 20;
    for (unsigned i = 0; i < count; ++i) {
        memcpy(package + pos, &bytes, 4);
        pos += 4;
        package[pos] = 0xff;
        package[pos + 1] = 0xd8;
        package[pos + 2] = i;
        package[pos + bytes - 2] = 0xff;
        package[pos + bytes - 1] = 0xd9;
        pos += bytes;
    }
    return pos;
}

int main(void) {
    memset(flash, 0xff, sizeof(flash));
    reboot(-1);
    boot_overlay_info_t info;
    assert(!boot_overlay_open(&info));
    size_t n = make_package(1, 2000, 1, 8);
    assert(boot_overlay_install(package, n));
    reboot(1);
    assert(boot_overlay_open(&info) && info.frame_count == 1);

    writes = 0;
    n = make_package(2, 10001, 100, 8);
    assert(!boot_overlay_install(package, n));
    n = make_package(2, 200, 1, 8);
    assert(!boot_overlay_install(package, n));
    n = make_package(1, 2000, 1, BOOT_OVERLAY_FRAME_MAX + 1);
    assert(!boot_overlay_install(package, n));
    n = make_package(2, 101, 2, 8);
    assert(!boot_overlay_install(package, n - 1));
    assert(!boot_overlay_install(package, n + 1));
    assert(!boot_overlay_install(package, sizeof(package)));
    package[n - 6] = 0xee;
    assert(!boot_overlay_install(package, n)); // bad second JPEG
    assert(!writes);

    // Fail both erases and tear each of data, index and final commit writes.
    n = make_package(2, 101, 2, 8);
    for (fail_at = 1; fail_at <= 5; ++fail_at) {
        writes = 0;
        assert(!boot_overlay_install(package, n));
        reboot(1);
        assert(boot_overlay_open(&info) && info.kind == 1);
    }
    fail_at = decodes = 0;
    n = make_package(2, 10000, 100, 26210);
    assert(boot_overlay_install(package, n) && decodes == 100);
    reboot(2);
    assert(boot_overlay_open(&info) && info.frame_count == 100);
    uint8_t dst[26210];
    size_t size;
    assert(!boot_overlay_read_frame(&info, 100, dst, sizeof(dst), &size));
    assert(!boot_overlay_read_frame(&info, 0, dst, 4, &size));
    // Direct skip to the last frame, no further partition reads or decoding.
    assert(boot_overlay_read_frame(&info, 99, dst, sizeof(dst), &size));
    assert(size == sizeof(dst) && dst[2] == 99 && reads == 2 && decodes == 100);
    flash[slot_base(&mock_part, 0) + SECTOR + info.frames[99].offset + 7] ^= 1;
    assert(!boot_overlay_read_frame(&info, 99, dst, sizeof(dst), &size));
    flash[slot_base(&mock_part, 0) + sizeof(commit_t)] ^= 1;
    assert(!boot_overlay_open(&info));
    assert(boot_overlay_restore_default());
    reboot(0);
    assert(!boot_overlay_open(&info) && !maps);
    return 0;
}
