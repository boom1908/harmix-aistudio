package com.boom.harmix.innertube

enum class AudioQuality(
    val id: String,
    val label: String,
    val detail: String
) {
    HIGH(
        id = "high",
        label = "High",
        detail = "Best available Opus / AAC (~160–256 kbps)"
    ),
    NORMAL(
        id = "normal",
        label = "Normal",
        detail = "Balanced quality & data (~128 kbps)"
    ),
    DATA_SAVER(
        id = "data_saver",
        label = "Data Saver",
        detail = "Lowest data usage (~48–64 kbps)"
    );

    companion object {
        fun fromId(raw: String?): AudioQuality =
            entries.firstOrNull { it.id.equals(raw, ignoreCase = true) } ?: HIGH
    }
}
