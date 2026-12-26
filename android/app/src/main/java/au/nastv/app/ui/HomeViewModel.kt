package au.nastv.app.ui

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import au.nastv.app.Friendly
import au.nastv.app.LibraryPage
import au.nastv.app.NasClient
import au.nastv.app.WatchProgress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class HomeUiState(
    val loading: Boolean = true,
    val real: HomeContent = HomeContent(),
    val demo: Boolean = false,
    val error: String = "",
    val serverKnown: Boolean = false,
) {
    val content: HomeContent get() = if (demo) DemoContent.sample else real
}

/**
 * Reads what the classic screens already keep: saved watch progress and the last NasTV server. Nothing is
 * written and no new storage is created, so the classic app and this one never disagree.
 */
class HomeViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("nastv", Context.MODE_PRIVATE)
    private val mutable = MutableStateFlow(HomeUiState())
    val state: StateFlow<HomeUiState> = mutable.asStateFlow()
    private var job: Job? = null

    fun setDemo(on: Boolean) = mutable.update { it.copy(demo = on) }

    fun refresh() {
        job?.cancel()
        mutable.update { it.copy(loading = true, error = "") }
        job = viewModelScope.launch(Dispatchers.IO) {
            val progress = WatchProgress.decode(prefs.getString("progress", "").orEmpty())
            val base = prefs.getString("nastvUrl", null)?.trim().orEmpty()
            var library: LibraryPage? = null
            var error = ""
            if (base.isNotEmpty()) {
                try {
                    val page = NasClient.library(base, false)
                    library = page
                    error = when {
                        page.error.isNotEmpty() -> page.error
                        !page.configured -> "This NasTV server has no library folder set up."
                        else -> ""
                    }
                } catch (e: Exception) {
                    error = Friendly.browseError(e)
                }
            }
            val real = HomeBuilder.build(progress, library)
            mutable.update { it.copy(loading = false, real = real, error = error, serverKnown = base.isNotEmpty()) }
        }
    }
}
