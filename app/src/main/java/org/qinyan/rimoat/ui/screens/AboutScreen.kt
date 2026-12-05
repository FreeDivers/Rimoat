package org.qinyan.rimoat.ui.screens

import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.res.Configuration
import androidx.core.net.toUri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.Image
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import org.qinyan.rimoat.R
import org.qinyan.rimoat.ui.components.ActionIconButton
import org.qinyan.rimoat.ui.components.AppSnackbarHost
import org.qinyan.rimoat.ui.components.ExpressivePageTopBar
import org.qinyan.rimoat.ui.components.ExpressiveSegmentedSurface
import org.qinyan.rimoat.ui.components.ExpressiveShapeTokens
import org.qinyan.rimoat.ui.components.TwoPaneLayout
import org.qinyan.rimoat.ui.components.rememberContentTopAppBarScrollBehavior
import org.qinyan.rimoat.ui.components.rememberWideLayout
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.qinyan.rimoat.ui.theme.ProvideExpressiveCanvas
import kotlinx.coroutines.launch

private const val ABOUT_BANNER_ASPECT_RATIO = 840f / 380f

@Composable
fun AboutScreen(onBack: () -> Unit, onLicensesClick: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val versionName = remember(context) {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
    }
    AboutContent(versionName, onBack, onLicensesClick, modifier)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AboutContent(versionName: String, onBack: () -> Unit, onLicensesClick: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val repositoryUrl = stringResource(R.string.about_repository_url)
    val repositoryLabel = stringResource(R.string.about_repository)
    val copyLabel = stringResource(android.R.string.copy)
    val unavailableMessage = stringResource(R.string.about_repository_unavailable)
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val wide = rememberWideLayout()
    val compactCorners = wide && LocalDensity.current.fontScale >= 1.5f
    val identityCardShape = RoundedCornerShape(if (compactCorners) 20.dp else 28.dp)
    val versionShape = if (compactCorners) MaterialTheme.shapes.small else MaterialTheme.shapes.medium
    val identityScroll = rememberScrollState()
    val linksScroll = rememberScrollState()
    val portraitScroll = rememberLazyListState()
    val scrollBehavior = rememberContentTopAppBarScrollBehavior(portraitScroll, enabled = !wide)

    ProvideExpressiveCanvas {
    Scaffold(
        modifier = modifier.let { if (scrollBehavior != null) it.nestedScroll(scrollBehavior.nestedScrollConnection) else it },
        containerColor = ExpressiveSurface.canvas,
        snackbarHost = { AppSnackbarHost(snackbar) },
        topBar = {
            ExpressivePageTopBar(
                title = stringResource(R.string.about_title),
                wide = wide,
                scrollBehavior = scrollBehavior,
                navigationIcon = {
                    ActionIconButton(stringResource(R.string.common_back), onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = null)
                    }
                }
            )
        }
    ) { padding ->
        val identity: @Composable () -> Unit = {
            Surface(
                shape = identityCardShape,
                color = ExpressiveSurface.card,
                modifier = Modifier
                    .widthIn(max = 600.dp)
                    .fillMaxWidth()
                    .let { if (wide) it else it.padding(horizontal = 16.dp) }
            ) {
                Column(
                    Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Image(
                        painter = painterResource(R.drawable.about_banner),
                        contentDescription = stringResource(R.string.app_name),
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(ABOUT_BANNER_ASPECT_RATIO)
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(
                                horizontal = if (wide) 12.dp else 20.dp,
                                vertical = if (wide) 12.dp else 16.dp
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Surface(
                            shape = versionShape,
                            color = if (ExpressiveSurface.isDark) {
                                MaterialTheme.colorScheme.surfaceContainerHigh
                            } else {
                                MaterialTheme.colorScheme.surfaceContainer
                            },
                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                        ) {
                            Text(
                                stringResource(R.string.about_version, versionName),
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp)
                            )
                        }
                    }
                }
            }
        }
        val links: @Composable () -> Unit = {
            val repositoryInteraction = remember { MutableInteractionSource() }
            val licensesInteraction = remember { MutableInteractionSource() }
            Column(
                Modifier
                    .widthIn(max = 600.dp)
                    .fillMaxWidth()
                    .let { if (wide) it else it.padding(horizontal = 16.dp) },
                verticalArrangement = Arrangement.spacedBy(ExpressiveShapeTokens.SegmentedGap)
            ) {
                ExpressiveSegmentedSurface(
                    index = 0,
                    count = 2,
                    interactionSource = repositoryInteraction,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    ListItem(
                        modifier = Modifier.combinedClickable(
                            interactionSource = repositoryInteraction, indication = ripple(), role = Role.Button,
                            onLongClickLabel = copyLabel,
                            onLongClick = {
                                context.getSystemService(ClipboardManager::class.java)
                                    .setPrimaryClip(ClipData.newPlainText(repositoryLabel, repositoryUrl))
                            },
                            onClick = {
                                try {
                                    context.startActivity(Intent(Intent.ACTION_VIEW, repositoryUrl.toUri()))
                                } catch (_: ActivityNotFoundException) {
                                    scope.launch { snackbar.showSnackbar(unavailableMessage, duration = SnackbarDuration.Short) }
                                }
                            }
                        ).heightIn(min = 64.dp),
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        headlineContent = { Text(stringResource(R.string.about_repository)) },
                        supportingContent = {
                            Text(repositoryUrl.removePrefix("https://"), maxLines = 2, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.clearAndSetSemantics { contentDescription = repositoryUrl })
                        },
                        leadingContent = {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surfaceContainer,
                                modifier = Modifier.size(40.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(Icons.Rounded.Code, contentDescription = null)
                                }
                            }
                        },
                        trailingContent = { Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null) }
                    )
                }
                ExpressiveSegmentedSurface(
                    index = 1,
                    count = 2,
                    interactionSource = licensesInteraction,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    ListItem(
                        modifier = Modifier
                            .clickable(interactionSource = licensesInteraction, indication = ripple(), role = Role.Button, onClick = onLicensesClick)
                            .heightIn(min = 64.dp),
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        headlineContent = { Text(stringResource(R.string.about_license)) },
                        leadingContent = {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surfaceContainer,
                                modifier = Modifier.size(40.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(Icons.Rounded.Description, contentDescription = null)
                                }
                            }
                        },
                        trailingContent = { Icon(Icons.Rounded.ChevronRight, contentDescription = null) }
                    )
                }
            }
        }
        if (wide) TwoPaneLayout(Modifier.fillMaxSize().padding(padding), primaryFraction = .4f,
            primary = { Column(Modifier.fillMaxSize().verticalScroll(identityScroll), horizontalAlignment = Alignment.CenterHorizontally) { identity() } },
            secondary = { Column(Modifier.fillMaxSize().verticalScroll(linksScroll)) { links() } })
        else LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            state = portraitScroll,
            contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            item { identity() }
            item { links() }
        }
    }
    }
}

@Preview(showBackground = true)
@Preview(showBackground = true, uiMode = Configuration.UI_MODE_NIGHT_YES)
@Preview(showBackground = true, widthDp = 320, heightDp = 480, fontScale = 2f)
@Preview(showBackground = true, widthDp = 640, heightDp = 360)
@Preview(showBackground = true, widthDp = 480, heightDp = 320, fontScale = 2f)
@Composable
private fun AboutPreview() {
    IrRemoteTheme { AboutContent(versionName = "1.0.0", onBack = {}, onLicensesClick = {}) }
}
