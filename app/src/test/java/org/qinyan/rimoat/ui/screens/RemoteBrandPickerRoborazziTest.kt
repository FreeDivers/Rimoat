package org.qinyan.rimoat.ui.screens

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.unit.LayoutDirection
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.LosslessWebPImageIoFormat
import com.github.takahirom.roborazzi.RoborazziOptions
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.qinyan.rimoat.data.ApplianceType
import org.qinyan.rimoat.data.db.IrBrand
import org.qinyan.rimoat.i18n.AppStrings
import org.qinyan.rimoat.i18n.R
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "zh-rCN-w411dp-h891dp-port-mdpi", application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
@OptIn(ExperimentalRoborazziApi::class)
class RemoteBrandPickerRoborazziTest {
    @get:Rule
    val compose = createComposeRule()

    private val app get() = RuntimeEnvironment.getApplication()
    private val options = RoborazziOptions(
        recordOptions = RoborazziOptions.RecordOptions(imageIoFormat = LosslessWebPImageIoFormat())
    )
    private val brands = listOf(
        IrBrand(483, "小米", "Xiaomi", "xiaomi", 5),
        IrBrand(58, "索尼", "Sony", "suoni", 4)
    )

    @Test
    fun customBrandRowsRenderMirroredArrowsInRtlAndApplyQuery() {
        AppStrings.initialize(app)
        var appliedCustom: String? = null
        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                    RemoteBrandPickerContent(
                        applianceType = ApplianceType.TV,
                        currentBrandText = "",
                        wide = false,
                        loadBrands = { brands },
                        onSelectCatalogBrand = {},
                        onApplyCustomBrand = { appliedCustom = it },
                        onBack = {}
                    )
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText(app.getString(R.string.screen_custom_brand)).assertIsDisplayed()
        compose.onRoot().captureRoboImage(
            "src/test/screenshots/brand_picker_rtl_default.webp",
            roborazziOptions = options
        )

        compose.onNode(hasSetTextAction()).performTextInput("MyBrand")
        compose.waitForIdle()
        val useQueryLabel = app.getString(R.string.screen_use_custom_brand, "MyBrand")
        compose.onNodeWithText(useQueryLabel).assertIsDisplayed()
        compose.onRoot().captureRoboImage(
            "src/test/screenshots/brand_picker_rtl_query.webp",
            roborazziOptions = options
        )
        compose.onNodeWithText(useQueryLabel).performClick()
        assertEquals("MyBrand", appliedCustom)
    }

    @Test
    fun customBrandRowsRenderInLtr() {
        AppStrings.initialize(app)
        compose.setContent {
            IrRemoteTheme(darkTheme = false, dynamicColor = false) {
                RemoteBrandPickerContent(
                    applianceType = ApplianceType.TV,
                    currentBrandText = "小米",
                    wide = false,
                    loadBrands = { brands },
                    onSelectCatalogBrand = {},
                    onApplyCustomBrand = {},
                    onBack = {}
                )
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText(app.getString(R.string.screen_custom_brand)).assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.screen_clear_brand)).assertIsDisplayed()
        compose.onRoot().captureRoboImage(
            "src/test/screenshots/brand_picker_ltr_default.webp",
            roborazziOptions = options
        )
    }
}
