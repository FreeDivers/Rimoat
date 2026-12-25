package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.i18n.R
import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.res.stringResource
import org.qinyan.rimoat.data.ButtonKey
import org.qinyan.rimoat.data.RemoteButton
import org.qinyan.rimoat.data.db.IrCategory
import org.qinyan.rimoat.data.db.IrRemoteModel
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.ProvideExpressiveCanvas
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.qinyan.rimoat.ui.viewmodel.AddRemoteUiState

@Preview(widthDp = 411, heightDp = 891, locale = "zh")
@Composable
internal fun CodeMatchingPortraitPreview() {
    val power = RemoteButton("power", stringResource(R.string.control_power), key = ButtonKey.POWER,
        iconName = "power", rawPattern = listOf(9000, 4500, 560))
    val volUp = RemoteButton("vol_up", stringResource(R.string.control_volume_up), key = ButtonKey.VOLUME_UP,
        iconName = "volume_up", rawPattern = listOf(9000, 4500, 570))
    val tvCategory = stringResource(R.string.screen_category_tv)
    val models = listOf(
        IrRemoteModel("preview_1", 1, tvCategory, 1, "Skyworth", "Skyworth", 1, "", 2),
        IrRemoteModel("preview_2", 1, tvCategory, 1, "Skyworth", "Skyworth", 2, "", 2)
    )
    IrRemoteTheme(dynamicColor = false) {
        ProvideExpressiveCanvas {
            Box(Modifier.fillMaxSize().background(ExpressiveSurface.canvas)) {
                CodeMatchingWizardView(
                    AddRemoteUiState(
                        remotes = models,
                        primaryTestKey = power,
                        secondaryTestKey = volUp,
                        allPreviewButtons = listOf(power, volUp)
                    ),
                    {}, {}, {}, {}
                )
            }
        }
    }
}

@Preview(widthDp = 640, heightDp = 360, locale = "en")
@Preview(widthDp = 480, heightDp = 320, locale = "ja", fontScale = 2f, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Composable
@androidx.annotation.VisibleForTesting
fun CodeMatchingLandscapePreview() {
    val power = RemoteButton("power", stringResource(R.string.control_power), key = ButtonKey.POWER,
        iconName = "power", rawPattern = listOf(9000, 4500, 560))
    val model = IrRemoteModel("preview_code", 1, "TV", 1, "", "Example", 1, "", 1)
    IrRemoteTheme(dynamicColor = false) {
        ProvideExpressiveCanvas {
            Box(Modifier.fillMaxSize().background(ExpressiveSurface.canvas)) {
                CodeMatchingWizardView(AddRemoteUiState(remotes = listOf(model), primaryTestKey = power,
                    allPreviewButtons = listOf(power), testedButton = power, canConfirmTest = true), {}, {}, {}, {})
            }
        }
    }
}

@Preview(widthDp = 640, heightDp = 360, locale = "en")
@Composable
@androidx.annotation.VisibleForTesting
fun SaveRemoteLandscapePreview() {
    IrRemoteTheme(dynamicColor = false) {
        ProvideExpressiveCanvas {
            Box(Modifier.fillMaxSize().background(ExpressiveSurface.canvas)) {
                ConfirmRemoteView(AddRemoteUiState(selectedCategory = IrCategory(1, stringResource(R.string.screen_category_tv), "TV", "tv"),
                    customRemoteName = "Living room"), {}, {})
            }
        }
    }
}
