private fun showAppOptionsDialog(app: AppEntry) {
    val favLabel = if (app.isFavorite) "Quitar del escritorio" else "Fijar en el escritorio"
    val options = arrayOf(favLabel, "Dividir pantalla con otra app", "Info de app", "Desinstalar")
    AlertDialog.Builder(this)
        .setTitle(app.label)
        .setItems(options) { _, which ->
            when (which) {
                0 -> {
                    val added = prefs.toggleFavorite(app.packageName)
                    allApps = allApps.map {
                        if (it.packageName == app.packageName) it.copy(isFavorite = added) else it
                    }
                    updateDesktopAndDrawer()
                }
                1 -> {
                    splitFirstApp = app
                    tvSplitHint.text = "Dividir «${app.label}» + … toca la segunda app (toca aquí para cancelar)"
                    tvSplitHint.visibility = View.VISIBLE
                    showScreen(Screen.DRAWER)
                }
                2 -> startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.parse("package:${app.packageName}")
                })
                3 -> startActivity(Intent(Intent.ACTION_DELETE).apply {
                    data = Uri.parse("package:${app.packageName}")
                })
            }
        }
        .show()
}
