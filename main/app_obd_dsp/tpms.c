#include "tpms.h"
#include "obd_group.h"

static bool read_bytes(const char **cursor, uint8_t *data, unsigned count)
{
    const char *p = *cursor;
    for (unsigned i = 0; i < count; ++i) {
        p += strspn(p, " \t");
        int high = group_digit(*p++);
        if (high < 0) return false;
        int low = group_digit(*p++);
        if (low < 0) return false;
        data[i] = (uint8_t)(high * 16 + low);
    }
    *cursor = p;
    return true;
}

tpms_reply_t tpms_parse_reply(const char *reply, tpms_wheels_t *out)
{
    const char *p = reply + strspn(reply, " \t\r\n");
    if (!strncmp(p, "OK", 2)) {
        p += 2;
        return !strcmp(p + strspn(p, " \t\r\n"), ">") ? TPMS_OK : TPMS_REJECTED;
    }
    // ATH0 / CAF1. With 2A extended addressing the first CAN frame carries
    // five bytes. Some adapters retain padding on the final numbered line.
    uint8_t frame[7];
    bool numbered = !strncmp(p, "007", 3);
    if (numbered) {
        p += 3;
        p += strspn(p, " \t\r\n");
        if (strncmp(p, "0:", 2)) return TPMS_REJECTED;
        p += 2;
        if (!read_bytes(&p, frame, 5)) return TPMS_REJECTED;
        p += strspn(p, " \t\r\n");
        if (strncmp(p, "1:", 2)) return TPMS_REJECTED;
        p += 2;
        if (!read_bytes(&p, frame + 5, 2)) return TPMS_REJECTED;
        p += strspn(p, " \t");
        if (group_digit(*p) >= 0) {
            uint8_t pad[4];
            if (!read_bytes(&p, pad, 4)) return TPMS_REJECTED;
        }
    } else if (!read_bytes(&p, frame, sizeof(frame))) return TPMS_REJECTED;
    if (strcmp(p + strspn(p, " \t\r\n"), ">")) return TPMS_REJECTED;

    // OBDb/Subaru-BRZ signalsets/v3/default.json. The three position maps
    // differ. Treat them as provisional until verified on the vehicle.
    *out = (tpms_wheels_t){0};
    if (!numbered && frame[0] == 0x62 && frame[1] == 0x10 && frame[2] == 0x22) {
        static const uint8_t index[] = {6, 5, 3, 4}; // RL RR FR FL, 0.2 psi
        for (unsigned i = 0; i < 4; ++i) {
            unsigned raw = frame[index[i]];
            if (raw && raw != 255) out->kpa[i] = (raw * 137895U + 50000U) / 100000U;
        }
        return TPMS_221022;
    }
    if (frame[0] != 0x61) return TPMS_REJECTED;
    if (frame[1] == 0x16) {
        static const uint8_t index[] = {4, 3, 2, 5}; // RL FR FL RR spare
        for (unsigned i = 0; i < 4; ++i) {
            int raw = frame[index[i]];
            if (!raw || raw == 255) continue;
            out->temp_c[i] = raw - 40;
            out->temp_mask |= 1U << i;
        }
        return TPMS_2116;
    }
    if (frame[1] == 0x15 || frame[1] == 0x30) {
        for (unsigned i = 0; i < 4; ++i) { // FL FR RL RR spare
            unsigned raw = frame[i + 2];
            if (raw > 29 && raw != 255) out->kpa[i] = ((raw - 29) * 100 + 29) / 58;
        }
        return frame[1] == 0x15 ? TPMS_2115 : TPMS_2130;
    }
    return TPMS_REJECTED;
}

tpms_reply_t tpms_query(tpms_exchange_fn exchange, const char *engine_header, const char *engine_timeout,
                tpms_reply_t request, tpms_wheels_t *out)
{
    *out = (tpms_wheels_t){0};
    tpms_wheels_t scratch = {0};
    bool ext = request != TPMS_221022;
    const char *command = request == TPMS_2116 ? "2116\r" : request == TPMS_2115 ? "2115\r"
                        : request == TPMS_2130 ? "2130\r" : "221022\r";
    // Unwind only accepted settings. A missing prompt or failed restore must
    // force ATZ before the next engine request, even on a partial setup.
    const struct { const char *set, *undo; } steps[] = {
        {ext ? "ATSH750\r" : "ATSH753\r", engine_header},
        {ext ? "ATCRA758\r" : "ATCRA75B\r", "ATCRA\r"},
        {ext ? "ATST96\r" : "ATST64\r", engine_timeout},
        {"ATFCSH750\r", NULL}, {"ATFCSD2A300000\r", NULL}, {"ATFCSM1\r", "ATFCSM0\r"},
        {"ATCEA2A\r", "ATCEA\r"}, {"ATCER2A\r", "ATCERF1\r"},
    };
    unsigned count = ext ? sizeof(steps) / sizeof(steps[0]) : 3;
    unsigned done = 0;
    for (; done < count; ++done) {
        tpms_reply_t reply = exchange(steps[done].set, &scratch);
        if (reply == TPMS_IO_ERROR) return TPMS_IO_ERROR;
        if (reply != TPMS_OK) break;
    }
    tpms_reply_t reply = TPMS_REJECTED;
    if (done == count) {
        reply = exchange(command, &scratch);
        if (reply == TPMS_IO_ERROR) return TPMS_IO_ERROR;
        if (reply == request) *out = scratch;
    }
    while (done) {
        const char *undo = steps[--done].undo;
        if (undo && exchange(undo, &scratch) != TPMS_OK) return TPMS_IO_ERROR;
    }
    return reply == request ? reply : TPMS_REJECTED;
}

void tpms_record(tpms_sample_t *cache, int64_t now_us, tpms_wheels_t wheels)
{
    bool any = wheels.temp_mask != 0;
    for (unsigned i = 0; i < 4; ++i) any |= wheels.kpa[i] != 0;
    cache->wheels = wheels;
    cache->status = any ? TPMS_FRESH : TPMS_NO_DATA;
    cache->received_us = now_us;
}

static tpms_status_t sample_status(const tpms_sample_t *sample, int64_t now_us)
{
    if (sample->status != TPMS_FRESH) return sample->status;
    int64_t age = now_us - sample->received_us;
    return age < 0 || age >= 45000000 ? TPMS_STALE : TPMS_FRESH;
}

tpms_view_t tpms_view(const tpms_cache_t *cache, int64_t now_us)
{
    tpms_view_t view = {.status = sample_status(&cache->pressure, now_us),
                        .temp_status = sample_status(&cache->temperature, now_us)};
    if (view.status == TPMS_FRESH)
        memcpy(view.wheels.kpa, cache->pressure.wheels.kpa, sizeof(view.wheels.kpa));
    if (view.temp_status == TPMS_FRESH) {
        memcpy(view.wheels.temp_c, cache->temperature.wheels.temp_c, sizeof(view.wheels.temp_c));
        view.wheels.temp_mask = cache->temperature.wheels.temp_mask;
    }
    return view;
}
