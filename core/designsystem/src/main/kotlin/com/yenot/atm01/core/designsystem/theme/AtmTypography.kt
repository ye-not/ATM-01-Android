package com.yenot.atm01.core.designsystem.theme

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object AtmTypography {

    val InstrumentValue = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Medium,
        fontSize = 24.sp
    )

    val InstrumentTitle = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Medium,
        fontSize = 14.sp,
        letterSpacing = 1.sp
    )

    val InstrumentLabel = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontSize = 11.sp,
        letterSpacing = 0.5.sp
    )

    val InstrumentData = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontSize = 14.sp
    )

    val Status = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontSize = 12.sp
    )

    val Body = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontSize = 14.sp
    )
}
