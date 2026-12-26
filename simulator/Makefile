TOOLBIN ?= tools/.cache/w64devkit/bin
CC := $(TOOLBIN)/gcc.exe
SHELL := $(TOOLBIN)/sh.exe
TARGET := simulator/build/brz_lvgl_sim.exe
LVGL_DIR := simulator/third_party/lvgl

CFLAGS := -B$(TOOLBIN)/ -std=gnu11 -O2 -Wall -Wextra -Wno-unused-parameter -DLV_CONF_INCLUDE_SIMPLE -Dstrlcat=sim_strlcat -include simulator/stubs/sim_compat.h -Isimulator -Isimulator/stubs -I$(LVGL_DIR) -Ifirmware/main -Ifirmware/main/export_path
LDLIBS := -lws2_32 -lgdi32 -luser32 -lm

LVGL_SRCS := $(shell find $(LVGL_DIR)/src -name '*.c')
APP_SRCS := simulator/native_sim.c simulator/sim_ui_port.c \
	firmware/main/app_obd_dsp/fuel_estimator.c \
	firmware/main/app_obd_dsp/tpms.c \
	firmware/main/app_obd_dsp/vehicle_profiles.c \
	firmware/main/export_path/ui_disp_item.c \
	firmware/main/export_path/screens/ui_ScreenPageLogo.c \
	firmware/main/export_path/screens/ui_ScreenPageGear.c \
	firmware/main/export_path/screens/ui_ScreenPageRpm.c \
	firmware/main/export_path/screens/ui_ScreenPageRpmWarn.c \
	firmware/main/export_path/screens/ui_ScreenPageSpeed.c \
	firmware/main/export_path/screens/ui_ScreenPageTpms.c \
	firmware/main/export_path/images/ui_img_tpms_zc6.c \
	firmware/main/export_path/images/ui_img_tpms_car.c \
	firmware/main/export_path/screens/ui_ScreenPageTemp.c \
	firmware/main/export_path/screens/ui_ScreenPageTempCustom.c \
	firmware/main/export_path/screens/ui_ScreenPageInfo.c \
	firmware/main/export_path/screens/ui_ScreenPageInfoCustom.c \
	firmware/main/export_path/screens/ui_ScreenPageNeedle.c \
	firmware/main/export_path/screens/ui_ScreenPageOilPressure.c \
	firmware/main/export_path/screens/ui_ScreenPageFuel.c \
	firmware/main/export_path/screens/ui_ScreenPageTripOverview.c \
	firmware/main/export_path/screens/ui_ScreenPageTripIntervals.c \
	firmware/main/export_path/screens/ui_ScreenPageTripHistory.c \
	firmware/main/export_path/screens/ui_ScreenPageChartConfig.c \
	firmware/main/export_path/screens/ui_ScreenPageChartAlarm.c \
	firmware/main/export_path/screens/ui_ScreenPageEasterEgg.c \
	firmware/main/export_path/screens/ui_ScreenPageBLEScan.c \
	firmware/main/export_path/screens/ui_ScreenPageSettings.c \
	firmware/main/export_path/screens/ui_ScreenPageMultiGauge.c \
	firmware/main/export_path/screens/ui_ScreenPageODBProtocal.c \
	firmware/main/export_path/fonts/ui_font_FontTypoderSize16.c \
	firmware/main/export_path/fonts/ui_font_FontTypoderSize20.c \
	firmware/main/export_path/fonts/ui_font_FontTypoderSize28.c \
	firmware/main/export_path/fonts/ui_font_FontTypoderSize24.c \
	firmware/main/export_path/fonts/ui_font_FontTypoderSize32.c \
	firmware/main/export_path/fonts/ui_font_FontTypoderSize36.c \
	firmware/main/export_path/fonts/ui_font_FontTypoderSize40.c \
	firmware/main/export_path/fonts/ui_font_FontTypoderSize44.c \
	firmware/main/export_path/fonts/ui_font_FontTypoderSize64.c \
	firmware/main/export_path/fonts/ui_font_FontTypoderSize56.c \
	firmware/main/export_path/fonts/ui_font_FontTypoderSize140.c \
	firmware/main/export_path/images/ui_img_pngblackear_png.c \
	firmware/main/export_path/images/pngLogoSTI.c

SOURCES := $(LVGL_SRCS) $(APP_SRCS)
OBJECTS := $(addprefix simulator/build/obj/,$(SOURCES:.c=.o))

.PHONY: all clean

all: $(TARGET)

$(addprefix simulator/build/obj/,$(APP_SRCS:.c=.o)): firmware/main/bsp_obd_dsp/gauge_layout.h simulator/stubs/bsp_obd_dsp/nvs_storage.h firmware/main/export_path/ui_page_items.h simulator/stubs/app_obd_dsp/vehicle_profiles.h

$(OBJECTS): simulator/lv_conf.h

simulator/build/obj/simulator/sim_ui_port.o: firmware/main/export_path/ui_status_indicator.h
simulator/build/obj/simulator/native_sim.o simulator/build/obj/simulator/sim_ui_port.o: simulator/sim_ui_port.h
simulator/build/obj/simulator/native_sim.o simulator/build/obj/firmware/main/app_obd_dsp/tpms.o simulator/build/obj/firmware/main/export_path/screens/ui_ScreenPageTpms.o: firmware/main/app_obd_dsp/tpms.h
simulator/build/obj/firmware/main/app_obd_dsp/vehicle_profiles.o: firmware/main/app_obd_dsp/vehicle_profiles.h firmware/main/app_obd_dsp/vehicle_custom_config.h

ifdef PREVIEW_FW_VERSION
simulator/build/obj/firmware/main/export_path/screens/ui_ScreenPageEasterEgg.o: CFLAGS += -DOBD_GAUGE_FIRMWARE_VERSION=\"$(PREVIEW_FW_VERSION)\"
simulator/build/obj/firmware/main/export_path/screens/ui_ScreenPageEasterEgg.o: firmware/CMakeLists.txt simulator/Makefile
endif

$(TARGET): $(OBJECTS)
	@mkdir -p $(dir $@)
	$(CC) -B$(TOOLBIN)/ $(OBJECTS) $(LDLIBS) -o $@

simulator/build/obj/%.o: %.c
	@mkdir -p $(dir $@)
	$(CC) $(CFLAGS) -c $< -o $@

clean:
	rm -rf simulator/build
