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

static const char *skip_space(const char *p)
{
    return p + strspn(p, " \t\r\n");
}

static bool end_reply(const char *p)
{
    return !strcmp(skip_space(p), ">");
}

static tpms_reply_t decode_wheels(const uint8_t frame[7], tpms_wheels_t *out);

// The ELM can report the 7-byte payload with or without ISO-TP control
// bytes. For both forms require a complete pair in this one prompt.
static bool numbered_frame(const char *p, bool pci, uint8_t frame[7])
{
    if (strncmp(p, "0:", 2)) return false;
    p += 2;
    uint8_t control[2];
    if (pci && (!read_bytes(&p, control, 2) || control[0] != 0x10 || control[1] != 7))
        return false;
    if (!read_bytes(&p, frame, 5)) return false;
    p = skip_space(p);
    if (strncmp(p, "1:", 2)) return false;
    p += 2;
    if (pci && (!read_bytes(&p, control, 1) || control[0] != 0x21)) return false;
    if (!read_bytes(&p, frame + 5, 2)) return false;
    if (!end_reply(p)) {
        uint8_t pad[4];
        if (!read_bytes(&p, pad, sizeof(pad)) || !end_reply(p)) return false;
    }
    return frame[0] == 0x61;
}

tpms_reply_t tpms_parse_reply(const char *reply, tpms_wheels_t *out)
{
    *out = (tpms_wheels_t){0};
    const char *p = skip_space(reply);
    if (!strncmp(p, "OK", 2)) return end_reply(p + 2) ? TPMS_OK : TPMS_REJECTED;
    uint8_t frame[7];
    if (!strncmp(p, "007", 3) || !strncmp(p, "0:", 2)) {
        bool pci = p[1] == ':';
        if (!numbered_frame(pci ? p : skip_space(p + 3), pci, frame))
            return TPMS_REJECTED;
    } else if (!read_bytes(&p, frame, sizeof(frame)) || !end_reply(p)) {
        return TPMS_REJECTED;
    }
    return decode_wheels(frame, out);
}

// ATH1 / CAF0 / CFC0: accept exactly one frame per exchange with a physical
// RX ID and a 2A address. A naked "0: 10 07 ..." must never trigger flow control.
tpms_reply_t tpms_parse_raw(const char *reply, tpms_raw_t *raw, tpms_wheels_t *out)
{
    *out = (tpms_wheels_t){0};
    const char *p = skip_space(reply);
    if (strncmp(p, "758", 3)) return TPMS_REJECTED;
    p += 3;
    uint8_t data[8];
    if (!read_bytes(&p, data, sizeof(data)) || !end_reply(p) || data[0] != 0x2A)
        return TPMS_REJECTED;
    if (!raw->first[0]) {
        if (data[1] != 0x10 || data[2] != 7 || data[3] != 0x61 || data[4] != raw->did)
            return TPMS_REJECTED;
        memcpy(raw->first, data + 3, sizeof(raw->first));
        return TPMS_FIRST;
    }
    if (data[1] != 0x21 || raw->first[0] != 0x61 || raw->first[1] != raw->did)
        return TPMS_REJECTED;
    uint8_t frame[7];
    memcpy(frame, raw->first, 5);
    memcpy(frame + 5, data + 2, 2);
    return decode_wheels(frame, out);
}

static tpms_reply_t decode_wheels(const uint8_t frame[7], tpms_wheels_t *out)
{
    // OBDb/Subaru-BRZ signalsets/v3/default.json. The three position maps
    // differ. Treat them as provisional until verified on the vehicle.
    *out = (tpms_wheels_t){0};
    if (frame[0] == 0x62 && frame[1] == 0x10 && frame[2] == 0x22) {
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
            if (!raw || raw > 160) continue; // BRZ SSM: -40 is missing, +120 C maximum.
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
                        tpms_reply_t request, bool raw_mode, tpms_wheels_t *out)
{
    *out = (tpms_wheels_t){0};
    tpms_wheels_t scratch = {0};
    const char *command;
    tpms_raw_t raw = {0};
    // Only these fixed read requests are allowed. In CAF0 the leading 2A
    // is the address, 02 the payload length and the trailing 1 tells the
    // ELM to release the prompt immediately after exactly one CAN frame.
    switch (request) {
    case TPMS_221022: command = "221022\r"; raw_mode = false; break;
    case TPMS_2115: command = raw_mode ? "2A0221151\r" : "2115\r"; raw.did = 0x15; break;
    case TPMS_2130: command = raw_mode ? "2A0221301\r" : "2130\r"; raw.did = 0x30; break;
    case TPMS_2116: command = raw_mode ? "2A0221161\r" : "2116\r"; raw.did = 0x16; break;
    default: return TPMS_REJECTED;
    }
    const bool ext = request != TPMS_221022;
    // Unwind only accepted settings. A missing prompt or failed restore must
    // force ATZ before the next engine request, even on a partial setup.
    const struct { const char *set, *undo; } steps[] = {
        {ext ? "ATSH750\r" : "ATSH753\r", engine_header},
        {ext ? "ATCRA758\r" : "ATCRA75B\r", "ATCRA\r"},
        {"ATAT0\r", "ATAT1\r"}, {"ATST96\r", engine_timeout},
        {raw_mode ? "ATH1\r" : "ATFCSH750\r", raw_mode ? "ATH0\r" : NULL},
        {raw_mode ? "ATCAF0\r" : "ATFCSD2A300000\r", raw_mode ? "ATCAF1\r" : NULL},
        {raw_mode ? "ATCFC0\r" : "ATFCSM1\r", raw_mode ? "ATCFC1\r" : "ATFCSM0\r"},
        {"ATCEA2A\r", "ATCEA\r"}, {"ATCER2A\r", "ATCERF1\r"},
    };
    unsigned count = !ext ? 4 : raw_mode ? 7 : sizeof(steps) / sizeof(steps[0]);
    unsigned done = 0;
    for (; done < count; ++done) {
        tpms_reply_t reply = exchange(steps[done].set, TPMS_OK, &scratch, NULL);
        if (reply == TPMS_IO_ERROR) return TPMS_IO_ERROR;
        if (reply != TPMS_OK) break;
    }
    tpms_wheels_t wheels = {0};
    tpms_reply_t reply = TPMS_REJECTED;
    if (done == count) {
        reply = exchange(command, request, &wheels, raw_mode ? &raw : NULL);
        // Flow control only for a verified, matching 758 2A 10 07 61 xx.
        // CF #1 has the remaining two bytes. No retry across transactions.
        if (raw_mode && reply == TPMS_FIRST)
            reply = exchange("2A3000001\r", request, &wheels, &raw);
        if (reply == TPMS_IO_ERROR) return TPMS_IO_ERROR;
    }
    while (done) {
        const char *undo = steps[--done].undo;
        if (undo && exchange(undo, TPMS_OK, &scratch, NULL) != TPMS_OK) return TPMS_IO_ERROR;
    }
    if (reply != request || !tpms_has_data(&wheels)) return TPMS_REJECTED;
    *out = wheels;
    return request;
}

bool tpms_has_data(const tpms_wheels_t *wheels)
{
    if (wheels->temp_mask) return true;
    for (unsigned i = 0; i < 4; ++i) if (wheels->kpa[i]) return true;
    return false;
}

void tpms_record(tpms_sample_t *cache, int64_t now_us, tpms_wheels_t wheels)
{
    cache->wheels = wheels;
    cache->status = tpms_has_data(&wheels) ? TPMS_FRESH : TPMS_NO_DATA;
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
