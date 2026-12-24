package org.qinyan.rimoat.tile

import android.app.PendingIntent
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.annotation.RequiresApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.qinyan.rimoat.IrRemoteApplication
import org.qinyan.rimoat.R as AppR
import org.qinyan.rimoat.data.RemoteProfile
import org.qinyan.rimoat.data.RemoteRepository
import org.qinyan.rimoat.i18n.AppLanguage
import org.qinyan.rimoat.i18n.R

class RemoteQuickTileService : TileService() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var listeningJob: Job? = null
    private var clickJob: Job? = null

    @Volatile
    private var cachedTargetRemoteId: String? = null

    internal var repositoryResolver: (() -> RemoteRepository?)? = null

    private fun resolveRepository(): RemoteRepository? {
        repositoryResolver?.let { return it() }
        val app = application as? IrRemoteApplication ?: return null
        return runCatching { app.graph.get<RemoteRepository>() }.getOrNull()
    }

    override fun onStartListening() {
        super.onStartListening()
        listeningJob?.cancel()
        val repository = resolveRepository()
        if (repository == null) {
            applyTileState(target = null)
            return
        }
        if (repository.isLoaded.value) {
            val initialTarget = selectQuickTileRemote(
                remotes = repository.remotes.value,
                hasLoadError = repository.loadError.value != null
            )
            applyTileState(initialTarget)
            listeningJob = serviceScope.launch {
                var lastApplied = initialTarget
                combine(repository.remotes, repository.loadError) { remotes, loadError ->
                    selectQuickTileRemote(
                        remotes = remotes,
                        hasLoadError = loadError != null
                    )
                }
                    .distinctUntilChanged()
                    .collect { target ->
                        if (target != lastApplied) {
                            lastApplied = target
                            applyTileState(target)
                        }
                    }
            }
        } else {
            applyTileState(target = null)
            listeningJob = serviceScope.launch {
                repository.awaitLoaded()
                combine(repository.remotes, repository.loadError) { remotes, loadError ->
                    selectQuickTileRemote(
                        remotes = remotes,
                        hasLoadError = loadError != null
                    )
                }
                    .distinctUntilChanged()
                    .collect { target ->
                        applyTileState(target)
                    }
            }
        }
    }

    override fun onStopListening() {
        listeningJob?.cancel()
        listeningJob = null
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        val repository = resolveRepository()
        if (repository == null) {
            dispatchQuickTileLaunch(remoteId = cachedTargetRemoteId)
            return
        }
        if (repository.isLoaded.value) {
            val target = selectQuickTileRemote(
                remotes = repository.remotes.value,
                hasLoadError = repository.loadError.value != null
            )
            dispatchQuickTileLaunch(remoteId = target?.id)
            return
        }
        clickJob?.cancel()
        clickJob = serviceScope.launch {
            withTimeoutOrNull(CLICK_LOAD_TIMEOUT_MS) {
                repository.awaitLoaded()
            }
            val target = if (repository.isLoaded.value) {
                selectQuickTileRemote(
                    remotes = repository.remotes.value,
                    hasLoadError = repository.loadError.value != null
                )
            } else {
                null
            }
            dispatchQuickTileLaunch(remoteId = target?.id ?: cachedTargetRemoteId)
        }
    }

    override fun onDestroy() {
        listeningJob?.cancel()
        clickJob?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun applyTileState(target: RemoteProfile?) {
        val tile = qsTile ?: return
        val localizedContext = runCatching { AppLanguage.wrap(this) }.getOrDefault(this)
        val label = localizedContext.getString(R.string.quick_tile_remote_label)
        val targetId = target?.id?.takeIf { it.isNotBlank() }
        cachedTargetRemoteId = targetId
        val targetName = target?.let { profile ->
            profile.name.trim().ifBlank { localizedContext.getString(R.string.app_name) }
        }
        tile.label = label
        tile.icon = Icon.createWithResource(this, AppR.drawable.ic_quick_tile_remote)
        tile.state = if (targetId != null) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            Api29TileHelper.setSubtitle(
                tile = tile,
                subtitle = targetName ?: localizedContext.getString(R.string.quick_tile_add_remote_subtitle)
            )
        }
        tile.contentDescription = if (targetName != null) {
            localizedContext.getString(R.string.quick_tile_remote_open_cd, targetName)
        } else {
            localizedContext.getString(R.string.quick_tile_remote_empty_cd)
        }
        tile.updateTile()
    }

    private fun dispatchQuickTileLaunch(remoteId: String?) {
        val resolvedId = remoteId?.takeIf { it.isNotBlank() }
        val intent = buildQuickTileLaunchIntent(this, resolvedId)
        if (resolvedId == null && isLocked) {
            unlockAndRun { launchAndCollapse(intent) }
        } else {
            launchAndCollapse(intent)
        }
    }

    private fun launchAndCollapse(intent: Intent) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val pendingIntent = PendingIntent.getActivity(
                this,
                REQUEST_CODE_QUICK_TILE_LAUNCH,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            Api34TileHelper.startActivityAndCollapse(this, pendingIntent)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private object Api29TileHelper {
        fun setSubtitle(tile: Tile, subtitle: CharSequence) {
            tile.subtitle = subtitle
        }
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private object Api34TileHelper {
        fun startActivityAndCollapse(service: TileService, pendingIntent: PendingIntent) {
            service.startActivityAndCollapse(pendingIntent)
        }
    }

    private companion object {
        const val CLICK_LOAD_TIMEOUT_MS = 500L
    }
}
