# USB data switch (AMOLED 1.75 / 1.75-B / 1.75-G)

The gauge SETTINGS page contains a USB button below RACECHRONO:

- `USB DATA: ON`: normal USB Serial/JTAG connection for a computer.
- `USB: POWER ONLY`: disable the USB data pads and D+ attachment pull-up;
  USB power remains connected. Tap again to restore USB data.

Short taps take effect without restarting the gauge. The selection is saved in
the independent NVS key `cfg/usbdata` and restored immediately after NVS startup,
before display/radio startup. New installations default to USB data enabled.
Missing, invalid or unreadable preferences keep USB enabled. If saving a change
fails, the button reports `USB: SAVE FAILED` and keeps the previous live state.

The switch does not call the recorder, reset trip accumulators, stop Bluetooth,
change GNSS time acquisition or enter OTA mode. It does not install TinyUSB,
impersonate a phone/drive, change GPIO19/20 into driven outputs, gate the shared
USB Serial/JTAG register clock, or write eFuses. The legacy LCD board has no
button and does not access this peripheral.

## Recovery and limits

When USB data is off, a computer cannot use the normal USB serial port, logs or
automatic reset-to-flash connection. Re-enable it on screen, or hold BOOT while
resetting to enter the ESP32-S3 ROM download mode. App/BLE updates remain
available. Older firmware ignores the new preference and uses its original USB
behavior, so returning to 4.0.7 restores ordinary USB access.

The ESP32-S3 ROM enables USB signaling before application code runs. This switch
cannot suppress that initial power-on window, and it cannot dismiss a popup
already shown by a headunit. Whether it eliminates the BRZ headunit warning,
whether the headunit continues supplying power after detach, and repeatable
detach/attach on the physical gauge require hardware tests. Enabling USB while
connected to the headunit can trigger its unsupported-device warning again.

## Local verification

`test_usb_data_mode.py` compiles the production controller against a fake NVS
and USB pad interface. It exercises default/invalid/missing preferences, boot
restore, repeated toggles, idempotent requests and open/write/commit failures.
It also compiles the legacy no-op implementation without native USB access.
GNSS and startup regression tests run separately. These tests do not simulate
USB electrical behavior or the headunit.

Reference: [Espressif USB Serial/JTAG](https://docs.espressif.com/projects/esp-idf/en/v5.5.3/esp32s3/api-guides/usb-serial-jtag-console.html)
and [power-on pull-up behavior](https://docs.espressif.com/projects/esp-iot-solution/en/latest/usb/usb_overview/usb_serial_jtag.html).
