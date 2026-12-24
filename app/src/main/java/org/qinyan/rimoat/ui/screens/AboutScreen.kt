@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package org.qinyan.rimoat.ui.screens

import org.qinyan.rimoat.i18n.R
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.res.Configuration
import android.os.Build
import androidx.core.net.toUri
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Gavel
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import org.qinyan.rimoat.data.OpenSourceLicenseCatalog
import org.qinyan.rimoat.ui.components.ActionIconButton
import org.qinyan.rimoat.ui.components.AppSnackbarHost
import org.qinyan.rimoat.ui.components.CategoryIconBadge
import org.qinyan.rimoat.ui.components.ExpressivePageTopBar
import org.qinyan.rimoat.ui.components.ExpressiveSegmentedListItem
import org.qinyan.rimoat.ui.components.ExpressiveShapeTokens
import org.qinyan.rimoat.ui.components.TwoPaneLayout
import org.qinyan.rimoat.ui.components.rememberContentTopAppBarScrollBehavior
import org.qinyan.rimoat.ui.components.rememberWideLayout
import org.qinyan.rimoat.ui.motion.AppMotion
import org.qinyan.rimoat.ui.motion.MotionAlertDialog
import org.qinyan.rimoat.ui.motion.StateSwap
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.IrRemoteTheme
import org.qinyan.rimoat.ui.theme.ProvideExpressiveCanvas

private const val ABOUT_BANNER_ASPECT_RATIO = 840f / 380f
internal const val PROJECT_LICENSE_ID = "project:FreeDivers/Rimoat"
private val aboutLicenseJson = Json { ignoreUnknownKeys = true }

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
    val copiedMessage = stringResource(R.string.about_repository_copied)
    val copyFailedMessage = stringResource(R.string.about_repository_copy_failed)
    val unavailableMessage = stringResource(R.string.about_repository_unavailable)
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var showProjectLicense by rememberSaveable { mutableStateOf(false) }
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
                        painter = painterResource(org.qinyan.rimoat.R.drawable.about_banner),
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
            Column(
                Modifier
                    .widthIn(max = 600.dp)
                    .fillMaxWidth()
                    .let { if (wide) it else it.padding(horizontal = 16.dp) },
                verticalArrangement = Arrangement.spacedBy(ExpressiveShapeTokens.SegmentedGap)
            ) {
                ExpressiveSegmentedListItem(
                    index = 0,
                    count = 3,
                    onLongClickLabel = copyLabel,
                    onLongClick = {
                        val copied = try {
                            val clipboard = context.getSystemService(ClipboardManager::class.java)
                            if (clipboard == null) {
                                false
                            } else {
                                clipboard.setPrimaryClip(ClipData.newPlainText(repositoryLabel, repositoryUrl))
                                true
                            }
                        } catch (_: RuntimeException) {
                            false
                        }
                        if (!copied) {
                            scope.launch { snackbar.showSnackbar(copyFailedMessage, duration = SnackbarDuration.Short) }
                        } else if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.S_V2) {
                            scope.launch { snackbar.showSnackbar(copiedMessage, duration = SnackbarDuration.Short) }
                        }
                    },
                    onClick = {
                        try {
                            context.startActivity(Intent(Intent.ACTION_VIEW, repositoryUrl.toUri()))
                        } catch (_: ActivityNotFoundException) {
                            scope.launch { snackbar.showSnackbar(unavailableMessage, duration = SnackbarDuration.Short) }
                        }
                    },
                    minHeight = 64.dp,
                    headlineContent = { Text(stringResource(R.string.about_repository)) },
                    supportingContent = {
                        Text(repositoryUrl.removePrefix("https://"), maxLines = 2, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.clearAndSetSemantics { contentDescription = repositoryUrl })
                    },
                    leadingContent = { CategoryIconBadge(icon = Icons.Rounded.Code, size = 40.dp) },
                    trailingContent = { Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null) }
                )
                ExpressiveSegmentedListItem(
                    index = 1,
                    count = 3,
                    onClick = { showProjectLicense = true },
                    minHeight = 64.dp,
                    headlineContent = { Text(stringResource(R.string.about_project_license)) },
                    supportingContent = { Text(stringResource(R.string.about_project_license_summary)) },
                    leadingContent = { CategoryIconBadge(icon = Icons.Rounded.Gavel, size = 40.dp) },
                    trailingContent = { Icon(Icons.Rounded.ChevronRight, contentDescription = null) }
                )
                ExpressiveSegmentedListItem(
                    index = 2,
                    count = 3,
                    onClick = onLicensesClick,
                    minHeight = 64.dp,
                    headlineContent = { Text(stringResource(R.string.about_license)) },
                    leadingContent = { CategoryIconBadge(icon = Icons.Rounded.Description, size = 40.dp) },
                    trailingContent = { Icon(Icons.Rounded.ChevronRight, contentDescription = null) }
                )
            }
        }
        if (showProjectLicense) {
            val licenseTextResult by produceState<Result<String>?>(null, context) {
                value = try {
                    Result.success(
                        withContext(Dispatchers.IO) {
                            val json = context.assets.open("open_source_licenses.json").bufferedReader().use { it.readText() }
                            val catalog = aboutLicenseJson.decodeFromString<OpenSourceLicenseCatalog>(json).validateDocuments()
                            val projectEntry = catalog.libraries.firstOrNull { it.id == PROJECT_LICENSE_ID }
                                ?: error("Missing project license entry")
                            projectEntry.documents.joinToString("\n\n") { docId -> catalog.documents.getValue(docId) }
                        }
                    )
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    Result.failure(error)
                }
            }
            MotionAlertDialog(
                onDismissRequest = { showProjectLicense = false },
                animateSize = false,
                title = { Text(stringResource(R.string.about_project_license)) },
                text = {
                    val stateKey = when {
                        licenseTextResult == null -> 0
                        licenseTextResult?.isSuccess == true -> 1
                        else -> 2
                    }
                    StateSwap(
                        target = stateKey,
                        modifier = Modifier.fillMaxWidth(),
                        enterSpec = AppMotion.current.fastEffectsSpec(),
                        crossfade = false
                    ) { key ->
                        when (key) {
                            0 -> Box(
                                Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 24.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                ContainedLoadingIndicator()
                            }
                            1 -> {
                                val text = licenseTextResult?.getOrNull().orEmpty()
                                Surface(
                                    shape = RoundedCornerShape(16.dp),
                                    color = ExpressiveSurface.dialogCard,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(max = 320.dp)
                                ) {
                                    val dialogScroll = rememberScrollState()
                                    SelectionContainer {
                                        Text(
                                            text = text,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .verticalScroll(dialogScroll)
                                                .padding(14.dp)
                                        )
                                    }
                                }
                            }
                            else -> Text(
                                text = stringResource(R.string.licenses_unavailable),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = { showProjectLicense = false },
                        shapes = ButtonDefaults.shapes(),
                        modifier = Modifier.heightIn(min = 48.dp)
                    ) {
                        Text(stringResource(R.string.screen_close))
                    }
                }
            )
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
