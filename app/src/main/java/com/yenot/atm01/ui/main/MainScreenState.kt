package com.yenot.atm01.ui.main

import com.yenot.atm01.core.domain.tracking.TrackingPredictionTime

data class MainScreenState(
    val radar: RadarUiState = RadarUiState(),
    val system: SystemUiState = SystemUiState(),
    val serviceMenuVisible: Boolean = false,
    val sourceMotionTime: (() -> TrackingPredictionTime)? = null
)
