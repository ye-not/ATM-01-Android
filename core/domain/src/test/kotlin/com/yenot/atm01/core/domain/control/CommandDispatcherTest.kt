package com.yenot.atm01.core.domain.control

import java.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CommandDispatcherTest {

    private val now =
        Instant.parse("2026-12-09T12:00:00Z")

    private fun request(
        command: ControlCommand
    ) = CommandRequest(
        command,
        InputOrigin.DIAGNOSTICS,
        now
    )

    @Test
    fun routesCommandToCorrectHandler() = runTest {
        val radar = FakeCommandHandler(
            { it is ControlCommand.Radar }
        )

        val system = FakeCommandHandler(
            { it is ControlCommand.System }
        )

        val dispatcher =
            DefaultCommandDispatcher(listOf(radar, system))

        val request = request(
            ControlCommand.Radar.ChangeZoom(2)
        )

        assertEquals(
            CommandResult.Executed,
            dispatcher.dispatch(request)
        )

        assertEquals(listOf(request), radar.completed)
        assertTrue(system.started.isEmpty())
    }

    @Test
    fun returnsUnsupportedWithoutHandler() = runTest {
        val dispatcher =
            DefaultCommandDispatcher(emptyList())

        assertEquals(
            CommandResult.Unsupported,
            dispatcher.dispatch(
                request(ControlCommand.Radar.Recenter)
            )
        )
    }

    @Test
    fun rejectsAmbiguousHandlerConfiguration() = runTest {
        val first = FakeCommandHandler({ true })
        val second = FakeCommandHandler({ true })

        val dispatcher =
            DefaultCommandDispatcher(listOf(first, second))

        val result = dispatcher.dispatch(
            request(ControlCommand.Radar.Recenter)
        )

        assertTrue(result is CommandResult.Failed)
        assertTrue(first.started.isEmpty())
        assertTrue(second.started.isEmpty())
    }

    @Test
    fun preservesRejectedResult() = runTest {
        val expected =
            CommandResult.Rejected("Access denied")

        val handler =
            FakeCommandHandler({ true }, expected)

        val dispatcher =
            DefaultCommandDispatcher(listOf(handler))

        assertEquals(
            expected,
            dispatcher.dispatch(
                request(ControlCommand.System.OpenServiceMenu)
            )
        )
    }

    @Test
    fun preservesFailedResult() = runTest {
        val expected =
            CommandResult.Failed("Execution failed")

        val handler =
            FakeCommandHandler({ true }, expected)

        val dispatcher =
            DefaultCommandDispatcher(listOf(handler))

        assertEquals(
            expected,
            dispatcher.dispatch(
                request(ControlCommand.Radar.Recenter)
            )
        )
    }

    @Test
    fun executesConcurrentCommandsSequentially() = runTest {
        val handler = FakeCommandHandler(
            predicate = { true },
            executionDelayMillis = 1000
        )

        val dispatcher =
            DefaultCommandDispatcher(listOf(handler))

        val first = request(
            ControlCommand.Radar.ChangeZoom(1)
        )

        val second = request(
            ControlCommand.Radar.ChangeZoom(-1)
        )

        val a = async { dispatcher.dispatch(first) }

        runCurrent()

        val b = async { dispatcher.dispatch(second) }

        runCurrent()

        assertEquals(listOf(first), handler.started)
        assertTrue(handler.completed.isEmpty())

        advanceTimeBy(1000)
        runCurrent()

        assertEquals(listOf(first), handler.completed)
        assertEquals(listOf(first, second), handler.started)

        advanceTimeBy(1000)
        runCurrent()

        assertEquals(CommandResult.Executed, a.await())
        assertEquals(CommandResult.Executed, b.await())

        assertEquals(
            listOf(first, second),
            handler.completed
        )
    }

    @Test
    fun cancellationReleasesDispatcher() = runTest {
        val handler = FakeCommandHandler(
            predicate = { true },
            executionDelayMillis = 1000
        )

        val dispatcher =
            DefaultCommandDispatcher(listOf(handler))

        val first = request(
            ControlCommand.Radar.ChangeZoom(1)
        )

        val second = request(
            ControlCommand.Radar.Recenter
        )

        val job = launch {
            dispatcher.dispatch(first)
        }

        runCurrent()

        job.cancelAndJoin()

        assertTrue(handler.completed.isEmpty())

        assertEquals(
            CommandResult.Executed,
            dispatcher.dispatch(second)
        )

        assertEquals(listOf(second), handler.completed)
    }

    @Test
    fun mapsAndDispatchesHardwareEvent() = runTest {
        val mapper = FakeInputMapper()

        val handler = FakeCommandHandler(
            { it is ControlCommand.Radar }
        )

        val dispatcher =
            DefaultCommandDispatcher(listOf(handler))

        val event = InputEvent(
            "test_zoom",
            InputOrigin.HARDWARE,
            InputAction.Rotate(3),
            now
        )

        val mapped =
            mapper.map(event) as InputMappingResult.Mapped

        assertEquals(
            CommandResult.Executed,
            dispatcher.dispatch(mapped.request)
        )

        assertEquals(
            ControlCommand.Radar.ChangeZoom(3),
            handler.completed.single().command
        )
    }
}
