package com.brz.obdstudio

data class CaptureStage(val profile: String, val label: String, val seconds: Double)

const val FULL_SECONDS = 600
const val GAUGE_SECONDS = 300

fun stageProgress(stage: Int, elapsed: Long): String {
    val limit = if (stage == 1) FULL_SECONDS else GAUGE_SECONDS
    val t = elapsed.coerceIn(0L, limit.toLong())
    return "${t / 60}:${(t % 60).toString().padStart(2, '0')} / ${limit / 60}:00"
}

fun quickCapturePlan(vehicle: String): List<CaptureStage> {
    if (vehicle == Modes.FORESTER) return listOf(CaptureStage(vehicle, "森林人全量采集", FULL_SECONDS.toDouble()))
    require(vehicle in listOf("zd8-mt", "zd8-at", "zc6-mt", "zc6-at")) { "请选择 ZD8/ZC6 的手动挡或自动挡车型" }
    return listOf(CaptureStage("all", "多模块全量采集", FULL_SECONDS.toDouble()),
        CaptureStage(vehicle, Modes.labels[Modes.ids.indexOf(vehicle)], GAUGE_SECONDS.toDouble()))
}

fun runQuickCapture(vehicle: String, cancelled: () -> Boolean, capture: (Int, CaptureStage) -> Unit) {
    quickCapturePlan(vehicle).forEachIndexed { index, stage ->
        if (cancelled() || Thread.currentThread().isInterrupted) throw InterruptedException("已停止")
        capture(index + 1, stage)
    }
}
