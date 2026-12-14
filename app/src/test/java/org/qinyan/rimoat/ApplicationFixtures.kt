package org.qinyan.rimoat

import kotlinx.coroutines.CoroutineScope
import org.qinyan.rimoat.data.*
import org.qinyan.rimoat.data.db.IrDatabaseRepository
import org.qinyan.rimoat.hardware.IrTransmitterManager
import org.qinyan.rimoat.hardware.learning.IrLearnerManager
import org.qinyan.rimoat.widget.WidgetRuntime

internal val IrRemoteApplication.applicationScope: CoroutineScope get() = graph.get()
internal val IrRemoteApplication.irDatabaseRepository: IrDatabaseRepository get() = graph.get()
internal val IrRemoteApplication.learnerManager: IrLearnerManager get() = graph.get()
internal val IrRemoteApplication.repository: RemoteRepository get() = graph.get()
internal val IrRemoteApplication.themePreferences: ThemePreferences get() = graph.get()
internal val IrRemoteApplication.transmitterManager: IrTransmitterManager get() = graph.get()
internal val IrRemoteApplication.widgets: WidgetRuntime get() = graph.get()
