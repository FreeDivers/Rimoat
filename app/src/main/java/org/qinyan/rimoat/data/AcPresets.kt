package org.qinyan.rimoat.data

enum class AcPreset(val panelKey: String, val settings: AcSettings?) {
    RESEND("preset:0", null),
    COOL("preset:1", AcSettings(temperature = 26)),
    HEAT("preset:2", AcSettings(temperature = 24, mode = AcMode.HEAT))
}

fun RemoteProfile.visibleAcPresets(): List<AcPreset> = AcPreset.entries
    .filter { it.panelKey !in panelLayout.hidden }
    .sortedBy { panelLayout.rank(it.panelKey) }
