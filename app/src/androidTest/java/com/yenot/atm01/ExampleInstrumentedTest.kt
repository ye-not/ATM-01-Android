package com.yenot.atm01

import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4

import org.junit.Test
import org.junit.runner.RunWith

import org.junit.Assert.*

/**
 * Instrumented test, which will execute on an Android device.
 *
 * See [testing documentation](http://d.android.com/tools/testing).
 */
@RunWith(AndroidJUnit4::class)
class ExampleInstrumentedTest {
    @Test
    fun useAppContext() {
        val runner = InstrumentationRegistry.getInstrumentation()
        // The isolated regression APK must never target the user's installation.
        val expected = when (runner.context.packageName) {
            "com.yenot.atm01.stagecheck.test" -> "com.yenot.atm01.stagecheck"
            else -> "com.yenot.atm01"
        }
        assertEquals(expected, runner.targetContext.packageName)
    }
}
