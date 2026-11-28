package org.qinyan.rimoat.ui.learning

import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.tooling.preview.Preview
import org.qinyan.rimoat.data.DeviceCategory
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.qinyan.rimoat.ui.theme.ProvideExpressiveCanvas

@Preview(widthDp = 640, heightDp = 360, locale = "en")
@Preview(widthDp = 480, heightDp = 320, locale = "ja", fontScale = 2f, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(widthDp = 411, heightDp = 891, locale = "zh")
@Composable
internal fun LearningSetupPreview() {
    IrRemoteTheme(dynamicColor = false) {
        ProvideExpressiveCanvas {
            Box(Modifier.fillMaxSize().background(ExpressiveSurface.canvas)) {
                LearningSetupContent(
                    CustomRemoteWizardUiState(remoteName = "Living room", category = DeviceCategory.TV),
                    {}, {}, {}, {}, {}
                )
            }
        }
    }
}
