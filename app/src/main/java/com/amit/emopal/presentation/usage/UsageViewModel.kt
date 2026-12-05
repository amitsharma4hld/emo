package com.amit.emopal.presentation.usage

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.amit.emopal.data.usage.UsageLog
import com.amit.emopal.domain.usage.UsagePeriod
import com.amit.emopal.domain.usage.UsageSummary
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class UsageUiState(
    val period: UsagePeriod = UsagePeriod.WEEK,
    val summary: UsageSummary? = null,
    val hasAnyData: Boolean = false
)

@HiltViewModel
class UsageViewModel @Inject constructor(private val usageLog: UsageLog) : ViewModel() {

    private val period = MutableStateFlow(UsagePeriod.WEEK)

    val uiState: StateFlow<UsageUiState> = combine(usageLog.sessions, period) { sessions, p ->
        UsageUiState(
            period = p,
            summary = sessions?.let { UsageSummary.of(it, p, System.currentTimeMillis()) },
            hasAnyData = !sessions.isNullOrEmpty()
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), UsageUiState())

    init {
        viewModelScope.launch { usageLog.load() }
    }

    fun select(p: UsagePeriod) { period.value = p }
}
