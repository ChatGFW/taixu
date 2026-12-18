package top.wkbin.taixu.ui.chat

import top.wkbin.taixu.runtime.DistributionCatalog

internal fun chatDistroDisplayName(activeDistroId: String): String =
    runCatching { DistributionCatalog.require(activeDistroId).displayName }.getOrDefault(activeDistroId)
