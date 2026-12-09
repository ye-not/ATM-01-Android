package com.yenot.atm01.ui.main

data class MainScreenState(
    val radar: RadarUiState = RadarUiState(),
    val system: SystemUiState = SystemUiState(),
    val serviceMenuVisible: Boolean = false
)
