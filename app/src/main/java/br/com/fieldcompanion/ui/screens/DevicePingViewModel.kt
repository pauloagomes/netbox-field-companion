package br.com.fieldcompanion.ui.screens

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import br.com.fieldcompanion.data.FieldRepository
import br.com.fieldcompanion.data.PingTracker

/** Owns the ping for one navigation entry across Activity recreation. */
internal class DevicePingViewModel : ViewModel() {
    private var repository: FieldRepository? = null
    private var tracker: PingTracker? = null

    fun trackerFor(repository: FieldRepository): PingTracker {
        tracker?.let { if (this.repository === repository) return it }
        cancelPings()
        this.repository = repository
        return PingTracker(viewModelScope, repository::ping).also { tracker = it }
    }

    fun cancelPings() {
        tracker?.cancelAll()
    }
}
