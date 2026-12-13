package org.qinyan.rimoat

import android.content.Context
import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.coerceAtLeast
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp as lerpDp
import androidx.compose.ui.util.lerp
import kotlin.coroutines.coroutineContext
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.qinyan.rimoat.data.HomeCardSubtitleMode
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.db.IrBrand
import org.qinyan.rimoat.i18n.cardBrandLabel
import org.qinyan.rimoat.ui.components.ExpressiveShapeTokens
import org.qinyan.rimoat.ui.components.getCategoryIcon
import org.qinyan.rimoat.ui.motion.AppMotion
import org.qinyan.rimoat.ui.screens.RemoteCardContent
import org.qinyan.rimoat.ui.screens.RemoteGridCardContent
import org.qinyan.rimoat.ui.theme.ExpressiveSurface
import org.qinyan.rimoat.ui.theme.ProvideExpressiveCanvas

internal data class CardFlightSession(
    val id: Long,
    val profile: RemoteProfile,
    val brandLabel: String?,
    val startBoundsInRoot: Rect?,
    val animationsEnabled: Boolean,
    val targetBoundsInRoot: Rect? = null,
    val targetIndex: Int = 0,
    val targetCount: Int = 1,
    val scrollCompleted: Boolean = false
)

/**
 * Coordinates the created-remote card flight overlay between creation flows and the home grid
 * without coupling [AppNavHost] to [org.qinyan.rimoat.ui.viewmodel.RemoteListViewModel].
 */
@Stable
internal class CardFlightController(private val appContext: Context) {
    private var flightSeq by mutableLongStateOf(0L)
    var pendingFlight by mutableStateOf<CardFlightSession?>(null)
    var highlightedRemoteId by mutableStateOf<String?>(null)

    val flightRemoteId: String?
        get() = pendingFlight?.profile?.id

    val hideFlightTarget: Boolean
        get() = pendingFlight?.let { it.animationsEnabled && it.startBoundsInRoot != null } == true

    fun startFlight(profile: RemoteProfile, startBounds: Rect?, brandLabel: String?) {
        val systemScale = runCatching {
            Settings.Global.getFloat(
                appContext.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f
            )
        }.getOrDefault(1f)
        highlightedRemoteId = null
        pendingFlight = CardFlightSession(
            id = ++flightSeq,
            profile = profile,
            brandLabel = brandLabel,
            startBoundsInRoot = startBounds,
            animationsEnabled = systemScale != 0f
        )
    }

    fun onTargetReady(id: String, bounds: Rect, index: Int, count: Int) {
        pendingFlight = pendingFlight?.takeIf { it.profile.id == id }
            ?.copy(targetBoundsInRoot = bounds, targetIndex = index, targetCount = count)
    }

    fun onScrollCompleted(id: String) {
        pendingFlight = pendingFlight?.takeIf { it.profile.id == id }
            ?.copy(scrollCompleted = true)
    }

    fun onHighlightFinished(id: String) {
        if (highlightedRemoteId == id) highlightedRemoteId = null
    }

    fun clearWhenLeavingHome() {
        pendingFlight = null
        highlightedRemoteId = null
    }
}

@Composable
internal fun rememberCardFlightController(context: Context): CardFlightController =
    remember(context.applicationContext) { CardFlightController(context.applicationContext) }

@Composable
internal fun CardFlightHost(
    controller: CardFlightController,
    isHomeActive: Boolean,
    homeCardSubtitleMode: HomeCardSubtitleMode,
    loadBrand: suspend (Int) -> IrBrand?,
    content: @Composable () -> Unit
) {
    var overlayCoords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    LaunchedEffect(isHomeActive) {
        if (!isHomeActive) {
            controller.clearWhenLeavingHome()
        }
    }

    val motion = AppMotion.current
    val flight = controller.pendingFlight
    var flightDestination by remember(flight?.id) { mutableStateOf<CardFlightSession?>(null) }
    val flightProgress = remember(flight?.id) { Animatable(0f) }
    val flightShadowProgress = remember(flight?.id) { Animatable(0f) }
    val flightOverlayAlpha = remember(flight?.id) { Animatable(1f) }

    LaunchedEffect(flight?.id) {
        val activeFlight = flight ?: return@LaunchedEffect
        val composeScale = coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
        val canAnimate = activeFlight.animationsEnabled && composeScale != 0f && activeFlight.startBoundsInRoot != null
        if (!canAnimate) {
            withTimeoutOrNull(600L) {
                snapshotFlow { controller.pendingFlight?.takeIf { it.id == activeFlight.id }?.scrollCompleted == true }
                    .first { it }
            }
            if (controller.pendingFlight?.id == activeFlight.id) {
                controller.pendingFlight = null
            }
            return@LaunchedEffect
        }
        val measured = withTimeoutOrNull(600L) {
            snapshotFlow {
                controller.pendingFlight?.takeIf { it.id == activeFlight.id && it.targetBoundsInRoot != null }
            }.first { it != null }
        }
        if (controller.pendingFlight?.id != activeFlight.id) return@LaunchedEffect
        if (measured?.targetBoundsInRoot == null) {
            flightOverlayAlpha.animateTo(0f, motion.fastEffectsSpec())
            if (controller.pendingFlight?.id == activeFlight.id) {
                controller.pendingFlight = null
            }
            return@LaunchedEffect
        }
        flightDestination = measured
        coroutineScope {
            launch { flightShadowProgress.animateTo(1f, motion.slowEffectsSpec()) }
            flightProgress.animateTo(1f, AppMotion.cardFlightSpatialSpec())
        }
        if (controller.pendingFlight?.id == activeFlight.id) {
            controller.highlightedRemoteId = activeFlight.profile.id
            controller.pendingFlight = null
        }
    }

    Box(Modifier.fillMaxSize().onGloballyPositioned { overlayCoords = it }) {
        content()
        if (flight != null && flight.animationsEnabled && flight.startBoundsInRoot != null) {
            val density = LocalDensity.current
            val context = LocalContext.current
            val catalogBrand by produceState<IrBrand?>(null, flight.profile.brandIdx, flight.brandLabel) {
                value = if (flight.brandLabel == null) {
                    flight.profile.brandIdx?.let { runCatching { loadBrand(it) }.getOrNull() }
                } else null
            }
            val settledDestination = flightDestination
            val destination = if (settledDestination != null && flight.targetBoundsInRoot != null) {
                flight
            } else {
                settledDestination
            }
            val overlayOrigin = overlayCoords?.positionInRoot() ?: Offset.Zero
            val startRect = flight.startBoundsInRoot.translate(-overlayOrigin)
            val measuredTargetRect = (settledDestination?.targetBoundsInRoot ?: flight.startBoundsInRoot).translate(-overlayOrigin)
            val targetRect = (destination?.targetBoundsInRoot ?: flight.startBoundsInRoot).translate(-overlayOrigin)
            val contentWidth = measuredTargetRect.width.coerceAtLeast(1f)
            val contentHeight = measuredTargetRect.height.coerceAtLeast(1f)
            val targetTopRadius = ExpressiveShapeTokens.SegmentedOuterRadius
            val targetBottomRadius = ExpressiveShapeTokens.SegmentedOuterRadius
            val resolvedBrand = flight.brandLabel ?: flight.profile.cardBrandLabel(catalogBrand, context)
            ProvideExpressiveCanvas {
                Surface(
                    color = ExpressiveSurface.card,
                    modifier = Modifier
                        .cardFlightLayer(
                            start = startRect,
                            target = targetRect,
                            targetTopRadius = targetTopRadius,
                            targetBottomRadius = targetBottomRadius,
                            progress = { flightProgress.value },
                            shadow = { flightShadowProgress.value },
                            opacity = { flightOverlayAlpha.value },
                            baseWidth = contentWidth,
                            baseHeight = contentHeight
                        )
                        .size(
                            width = with(density) { contentWidth.toDp() },
                            height = with(density) { contentHeight.toDp() }
                        )
                        .testTag("shared_flight_card_overlay")
                ) {
                    Box(Modifier.fillMaxSize()) {
                        RemoteCardContent(
                            name = flight.profile.name,
                            icon = getCategoryIcon(flight.profile),
                            room = flight.profile.room,
                            visibleBrand = resolvedBrand,
                            isFavorite = false,
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    alpha = (1f - flightShadowProgress.value / 0.45f).coerceIn(0f, 1f)
                                }
                        ) {
                            Box(Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp), contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Rounded.MoreVert,
                                    contentDescription = null,
                                    tint = LocalContentColor.current
                                )
                            }
                        }
                        RemoteGridCardContent(
                            name = flight.profile.name,
                            icon = getCategoryIcon(flight.profile),
                            room = flight.profile.room,
                            visibleBrand = resolvedBrand,
                            isFavorite = false,
                            showRoom = homeCardSubtitleMode.showRoom,
                            showBrand = homeCardSubtitleMode.showBrand,
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    alpha = ((flightShadowProgress.value - 0.15f) / 0.55f).coerceIn(0f, 1f)
                                }
                        ) {
                            Box(Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp), contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Rounded.MoreVert,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

internal fun Modifier.cardFlightLayer(
    start: Rect,
    target: Rect,
    targetTopRadius: Dp,
    targetBottomRadius: Dp,
    progress: () -> Float,
    shadow: () -> Float,
    opacity: () -> Float,
    baseWidth: Float = target.width,
    baseHeight: Float = target.height
): Modifier = graphicsLayer {
    val fraction = progress()
    translationX = lerp(start.left, target.left, fraction)
    translationY = lerp(start.top, target.top, fraction)
    scaleX = lerp(start.width, target.width, fraction).coerceAtLeast(1f) / baseWidth.coerceAtLeast(1f)
    scaleY = lerp(start.height, target.height, fraction).coerceAtLeast(1f) / baseHeight.coerceAtLeast(1f)
    transformOrigin = TransformOrigin(0f, 0f)
    val outerRadius = ExpressiveShapeTokens.SegmentedOuterRadius
    val topRadius = lerpDp(outerRadius, targetTopRadius, fraction).coerceAtLeast(0.dp)
    val bottomRadius = lerpDp(outerRadius, targetBottomRadius, fraction).coerceAtLeast(0.dp)
    shape = RoundedCornerShape(topRadius, topRadius, bottomRadius, bottomRadius)
    shadowElevation = (2f * sin(shadow() * PI.toFloat())).coerceAtLeast(0f).dp.toPx()
    alpha = opacity().coerceIn(0f, 1f)
    clip = true
}
