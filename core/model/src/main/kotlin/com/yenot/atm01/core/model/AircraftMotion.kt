package com.yenot.atm01.core.model

data class AircraftMotion(
    val groundSpeedMetersPerSecond: Double? = null,
    val trackDegrees: Double? = null,
    val headingDegrees: Double? = null,
    val verticalRateMetersPerSecond: Double? = null,
    val onGround: Boolean? = null
) {
    init {
        require(
            groundSpeedMetersPerSecond == null ||
                (groundSpeedMetersPerSecond.isFinite() &&
                    groundSpeedMetersPerSecond >= 0.0)
        )
        require(
            trackDegrees == null ||
                (trackDegrees >= 0.0 && trackDegrees < 360.0)
        )
        require(
            headingDegrees == null ||
                (headingDegrees >= 0.0 && headingDegrees < 360.0)
        )
        require(verticalRateMetersPerSecond?.isFinite() != false)
    }
}
