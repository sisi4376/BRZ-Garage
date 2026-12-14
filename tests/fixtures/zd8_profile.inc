{
        // BRZ ZD8 6MT through the driver's-footwell OBD-II connector. Gen2 cars
        // gateway/filter the raw powertrain CAN broadcasts at this connector, so
        // repeatedly entering ATMA cannot reliably see 0x241 and only stalls the
        // high-priority RPM/speed queries. Prefer A4 when the ECU really provides
        // a stable ratio, otherwise use synchronized RPM/speed inference.
        .name = "ZD8",
        .final_drive_ratio = 4.100f,
        .tire_rolling_radius_m = 0.315f,   // User car / OEM size: 215/40R18
        .gear_count = 6,
        .gear_ratios = {0, 3.626f, 2.189f, 1.541f, 1.213f, 1.000f, 0.767f},
        .gear_tolerance = 0.15f,
        .obd_standard_gear_pid = true,
        .oil_temp_strategy = {
            .primary = OIL_TEMP_MODE_PID_5C,        // ZD8 supports standard PID 5C
            .secondary = OIL_TEMP_MODE_NONE,
            .tertiary = OIL_TEMP_MODE_NONE,
        },
        .forced_protocol = 6,
        .can_broadcast_mode = false,
        .obd_timeout = 0x0A,
        .poll_gap_ms = 1,
    }
