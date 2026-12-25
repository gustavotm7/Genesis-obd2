package io.github.gustavotm7.obd.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.gustavotm7.obd.R
import io.github.gustavotm7.obd.control.WorkflowId
import io.github.gustavotm7.obd.diag.EcuKind
import io.github.gustavotm7.obd.workflows.Ask
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Makes the pictures for the store from the app itself, 1080 × 1920, when the PDF_OUT folder is set.
 * To be run on the release variant, which has no test tools: see docs/store_listing.md.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w432dp-h768dp-400dpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StorePicturesTest : ScreenRig() {
    private val dir: String? = System.getProperty("pdf.out")

    @Before fun onlyWhenAskedFor() = assumeTrue(dir != null)

    /** The store takes no transparency. */
    private fun picture(name: String, width: Int = 1080, height: Int = 1920) {
        shot(name)
        val f = File(dir!!, "$name.png")
        val b = BitmapFactory.decodeFile(f.path)
        val cut = Bitmap.createBitmap(b, 0, 0, width, height).copy(Bitmap.Config.ARGB_8888, true).apply { setHasAlpha(false) }
        f.outputStream().use { cut.compress(Bitmap.CompressFormat.PNG, 100, it) }
        assertEquals(width to height, cut.width to cut.height)
    }

    @Test fun screens() {
        connected()
        picture("store-1-codes")
        tap("Report")
        rule.waitUntil(60_000) { vm.reports.state.value.let { it.busy == null && it.extra != null } }
        rule.waitForIdle()
        picture("store-2-report")
        tap("Tools")
        picture("store-4-tools")
        tap("Live")
        rule.runOnUiThread { vm.live.large.set(true) }
        rule.waitUntil(20_000) { vm.live.state.value.values.size >= vm.live.state.value.selected.size - 2 }
        rule.waitForIdle()
        picture("store-3-live")
        rule.runOnUiThread { vm.live.large.set(false) }
        vm.workflows.timeScale = 0.2
        rule.runOnUiThread { vm.open(Tools.of(WorkflowId.MISFIRE)) }
        tap("Tools")
        rule.waitUntil(60_000) { vm.workflows.running.value!!.workflow.state.value.step?.ask == Ask.SWAP_COIL }
        rule.waitForIdle()
        picture("store-5-guided-test")
    }

    @Test fun bannerAndIcon() {
        rule.runOnUiThread { rule.activity.setContent { ObdTheme { Banner() } } }
        rule.waitForIdle()
        picture("store-banner", 1024, 500)
        rule.runOnUiThread { rule.activity.setContent { ObdTheme { Box(Modifier.fillMaxSize()) { Logo(px(512)) } } } }
        rule.waitForIdle()
        picture("store-icon", 512, 512)
    }

    private fun px(n: Int): Dp = (n / 2.5f).dp

    /** The visible middle of the launcher icon, with square corners: the store rounds them itself. */
    @Composable private fun Logo(size: Dp) = Box(Modifier.size(size).clipToBounds(), Alignment.Center) {
        for (r in listOf(R.drawable.ic_launcher_background, R.drawable.ic_launcher_foreground)) Image(painterResource(r), null, Modifier.requiredSize(size * 1.5f))
    }

    @Composable private fun Banner() = Column(
        Modifier.size(px(1024), px(500)).background(Palette.bg).padding(horizontal = px(64)), Arrangement.SpaceEvenly,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(px(40))) {
            AppMark(Modifier.size(px(176)))
            Column {
                Text("OBD Bench", color = Palette.ink, fontSize = 40.sp, fontWeight = FontWeight.SemiBold)
                Text("Fault codes, live data, guided tests", color = Palette.muted, fontSize = 15.sp)
            }
        }
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
            for (k in EcuKind.USUAL) Icon(k.symbol, null, Modifier.size(px(76)), tint = if (k == EcuKind.BRAKES) Palette.bad else Palette.ink)
        }
    }
}
