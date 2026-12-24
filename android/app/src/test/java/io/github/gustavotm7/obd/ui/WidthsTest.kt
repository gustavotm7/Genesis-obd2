package io.github.gustavotm7.obd.ui

import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performScrollToNode
import io.github.gustavotm7.obd.transport.DemoCar
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The two busiest pages on other screens: a large phone, a phone on its side, a tablet. */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WidthsTest(private val qualifiers: String) : ScreenRig() {
    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun sizes() = listOf("w411dp-h891dp-xhdpi", "w740dp-h360dp-land-xhdpi", "w800dp-h1280dp-xhdpi")
    }

    @Test fun carAndTools() {
        RuntimeEnvironment.setQualifiers(qualifiers)
        rule.activityRule.scenario.recreate()
        connected(DemoCar.VW_11BIT)
        shows("Scan all")
        rule.onAllNodes(hasScrollAction())[0].performScrollToNode(hasText("P0301", substring = true))
        val name = qualifiers.substringBefore('-')
        shot("w-$name-car")
        tap("Tools")
        shows("Misfire")
        shot("w-$name-tools")
    }
}
