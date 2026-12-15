package com.yenot.atm01.core.domain.control

import com.yenot.atm01.core.domain.radar.RadarFilters
import com.yenot.atm01.core.domain.radar.RadarGesture
import com.yenot.atm01.core.domain.tracking.TrackKey

sealed interface ControlCommand {

    enum class DataTagMode { OFF, BASIC, FULL }

    sealed interface Radar : ControlCommand {

        data class ChangeZoom(
            val steps: Int
        ) : Radar {
            init {
                require(steps != 0)
            }
        }

        data class Events(val panel: String?) : Radar
        data class EventPreferences(val value: com.yenot.atm01.core.domain.events.EventOptions) : Radar

        data object Recenter : Radar

        data object CycleMap : Radar

        sealed interface Place : Radar {
            data object Locate : Place
            data class ManualHome(val point: com.yenot.atm01.core.model.GeoPoint) : Place
            data class Add(val name: String, val point: com.yenot.atm01.core.model.GeoPoint, val site: Long? = null) : Place
            data class Rename(val key: String, val name: String) : Place
            data class Move(val key: String, val step: Int) : Place
            data class Delete(val key: String) : Place
            data class Open(val id: Long? = 0L) : Place
            data class Center(val point: com.yenot.atm01.core.model.GeoPoint) : Place
            data class Reference(val point: com.yenot.atm01.core.model.GeoPoint) : Place
        }

        data object CycleDataTagMode : Radar

        data object CycleVectorMode : Radar

        data object CycleTrailMode : Radar

        data class Transform(val gesture: RadarGesture) : Radar

        data class SelectAircraft(
            val aircraftId: String
        ) : Radar {
            init {
                require(aircraftId.isNotBlank())
            }
        }

        data class SelectEventTrack(val session: String, val key: TrackKey) : Radar
        data class SelectTrack(val key: TrackKey) : Radar

        enum class ClearFilter : Radar { AIRBORNE, GROUND, MINIMUM, MAXIMUM }
        data class SetFilters(val filters: RadarFilters) : Radar

        data object CycleAlertRadius : Radar

        data object ToggleFollow : Radar

        data object ClearSelection : Radar
    }

    sealed interface System : ControlCommand {

        data class SetBrightness(
            val percent: Int
        ) : System {
            init {
                require(percent in 0..100)
            }
        }

        data object OpenServiceMenu : System

        data object CloseServiceMenu : System
    }
}
