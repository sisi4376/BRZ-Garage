package com.brz.gauge.trips

enum class BrzBody(val heroDescription: String, val frontPlateQuad: FloatArray) {
    ZD8("第二代 Subaru BRZ ZD8 三维车辆模型", floatArrayOf(
            0.768657f, 0.587020f, // top-left
            0.890448f, 0.580752f, // top-right
            0.892239f, 0.649708f, // bottom-right
            0.770448f, 0.655976f, // bottom-left
        )),
    ZC6("第一代 Subaru BRZ ZC6 三维车辆模型", floatArrayOf(
            0.763096f, 0.607513f, // top-left
            0.886630f, 0.596958f, // top-right
            0.888194f, 0.666154f, // bottom-right
            0.763878f, 0.676709f, // bottom-left
        ));
}

/** Wire IDs are persisted on both the gauge and the phone. */
enum class SupportedVehicleModel(val profileIndex: Int, val body: BrzBody, val isAutomatic: Boolean) {
    ZD8(4, BrzBody.ZD8, false),
    ZC6(1, BrzBody.ZC6, false),
    ZD8_AT(17, BrzBody.ZD8, true),
    ZC6_AT(16, BrzBody.ZC6, true);

    val bodyName: String get() = body.name
    val transmission: String get() = if (isAutomatic) "6AT" else "6MT"
    val title: String get() = "Subaru BRZ $bodyName $transmission"
    val homeSubtitle: String get() = "SUBARU  /  $bodyName · $transmission"
    val heroDescription: String get() = body.heroDescription
    val frontPlateQuad: FloatArray get() = body.frontPlateQuad

    companion object {
        const val DEFAULT_PROFILE_INDEX = 4
        fun fromProfileIndex(index: Int?): SupportedVehicleModel? =
            entries.firstOrNull { it.profileIndex == index }
    }
}
