package app.blinkengraphs

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.test.core.app.ApplicationProvider
import app.blinkengraphs.ui.AppScreen
import app.blinkengraphs.ui.Opened
import app.blinkengraphs.ui.TargetSearch
import com.github.takahirom.roborazzi.captureRoboImage
import java.util.Locale
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Draws every screen from made-up data. `./gradlew :app:recordRoborazziDebug` writes them to `app/build/screenshots`; a plain test run only checks that they draw. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w412dp-h2600dp-420dpi")
class Screenshots {
    @get:Rule val compose = createComposeRule()

    @Before fun language() = Locale.setDefault(Locale.US)

    private fun shoot(name: String, demo: Demo, appearance: Appearance = Appearance.DARK, opened: Opened = Opened(), change: AppModel.() -> Unit = {}) {
        val model = demo.model(ApplicationProvider.getApplicationContext())
        model.set(appearance)
        model.change()
        compose.setContent { AppScreen(model, opened) }
        compose.onRoot().captureRoboImage("build/screenshots/$name.png")
    }

    private fun height(dp: Int) = RuntimeEnvironment.setQualifiers("+h${dp}dp")

    @Test fun connection() = shoot("connection", Demo.WIFI)
    @Test fun connectionLight() = shoot("connection-light", Demo.WIFI, Appearance.LIGHT)
    @Test fun ispLoss() = shoot("isp-loss", Demo.ISP_LOSS, opened = Opened(steps = true))
    @Test fun ispLossTop() { height(915); shoot("isp-loss-top", Demo.ISP_LOSS) }
    @Test fun targetDown() { height(1500); shoot("target-down", Demo.TARGET_DOWN) }
    @Test fun targetWaiting() { height(1400); shoot("target-waiting", Demo.TARGET_WAITING) }
    @Test fun cellular() { height(1500); shoot("cellular", Demo.CELLULAR, opened = Opened(advanced = true)) }
    @Test fun offline() { height(915); shoot("offline", Demo.OFFLINE) }
    @Test fun captive() { height(915); shoot("captive", Demo.CAPTIVE) }
    @Test fun checking() { height(915); shoot("checking", Demo.CHECKING) }
    @Test fun domain() { height(3000); shoot("domain", Demo.DOMAIN) { view = TargetView.DOMAIN } }
    @Test fun domainTop() { height(915); shoot("domain-top", Demo.DOMAIN) { view = TargetView.DOMAIN } }
    @Test fun email() { height(1900); shoot("email", Demo.DOMAIN) { view = TargetView.EMAIL } }
    @Test fun services() { height(915); shoot("services", Demo.DOMAIN) { view = TargetView.SERVICES } }
    @Test fun settings() { height(915); shoot("settings", Demo.WIFI, opened = Opened(settings = true)) }
    @Test fun picker() { height(915); shoot("picker", Demo.TARGET_DOWN, opened = Opened(search = TargetSearch("shop.example.com"))) }
    @Test fun hacker() { height(1500); shoot("hacker", Demo.WIFI) { choose("hacker", isDark = true) } }
    @Test fun tablet() { RuntimeEnvironment.setQualifiers("w1280dp-h800dp-land-240dpi"); shoot("tablet", Demo.WIFI) }
    @Test fun largeText() { RuntimeEnvironment.setFontScale(2f); height(2000); shoot("large-text", Demo.ISP_LOSS) }
    @Test fun store() { height(915); shoot("phone", Demo.WIFI) }
}
