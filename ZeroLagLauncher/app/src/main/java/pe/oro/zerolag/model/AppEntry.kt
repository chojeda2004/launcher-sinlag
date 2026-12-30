package pe.oro.zerolag.model

data class AppEntry(
    val label: String,
    val packageName: String,
    val activityName: String,
    val isFavorite: Boolean = false
)

data class SplitPair(
    val id: String,
    val app1Pkg: String,
    val app1Label: String,
    val app2Pkg: String,
    val app2Label: String,
    val app1Act: String = "",
    val app2Act: String = ""
)
