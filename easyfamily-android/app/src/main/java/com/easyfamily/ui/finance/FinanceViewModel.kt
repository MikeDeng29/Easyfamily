package com.easyfamily.ui.finance

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.easyfamily.data.ApiClient
import com.easyfamily.data.FamilyBillStatsData
import com.easyfamily.data.FinanceRoleData
import com.easyfamily.data.HealthReportData
import com.easyfamily.data.local.AuthDataStore
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import javax.inject.Inject

data class FinanceUiState(
    val selectedMonth: String = currentMonth(),
    val healthReport: HealthReportData? = null,
    val familyBillStats: FamilyBillStatsData? = null,
    val financeRole: FinanceRoleData? = null,
    val shared: Boolean = false, // 正在看别人分享给我的（只读）
    val loading: Boolean = false,
    val error: String? = null
)

private fun currentMonth(): String {
    val now = LocalDate.now()
    return now.format(DateTimeFormatter.ofPattern("yyyy-MM"))
}

@HiltViewModel
class FinanceViewModel @Inject constructor(
    private val authDataStore: AuthDataStore
) : ViewModel() {

    private val _uiState = MutableStateFlow(FinanceUiState())
    val uiState: StateFlow<FinanceUiState> = _uiState.asStateFlow()

    private suspend fun token(): String = authDataStore.accessToken.first()

    fun show(shared: Boolean) {
        _uiState.value = _uiState.value.copy(shared = shared, healthReport = null)
        loadAll()
    }

    fun loadAll() {
        val shared = _uiState.value.shared
        viewModelScope.launch {
            _uiState.value = _uiState.value.copy(loading = true, error = null)
            try {
                val t = token()
                val month = _uiState.value.selectedMonth
                val report = runCatching { ApiClient.getHealthReport(t, month, shared) }.getOrNull()
                val billStats = runCatching { ApiClient.getFamilyBillStats(t, month) }.getOrNull()
                val role = runCatching { ApiClient.getFinanceRole(t) }.getOrNull()
                if (shared != _uiState.value.shared || month != _uiState.value.selectedMonth) return@launch // 加载期间切换了
                if (shared && role != null && role.sharedByName == null) { // 对方撤销了授权，回到自己的
                    _uiState.value = _uiState.value.copy(financeRole = role)
                    show(false)
                    return@launch
                }
                _uiState.value = _uiState.value.copy(
                    healthReport = report,
                    familyBillStats = billStats,
                    financeRole = role ?: _uiState.value.financeRole,
                    loading = false
                )
            } catch (e: Exception) {
                _uiState.value = _uiState.value.copy(loading = false, error = e.message)
            }
        }
    }

    fun selectMonth(month: String) {
        _uiState.value = _uiState.value.copy(selectedMonth = month)
        loadAll()
    }

    fun recentMonths(): List<String> {
        val formatter = DateTimeFormatter.ofPattern("yyyy-MM")
        val now = LocalDate.now()
        return (0 until 12).map { i ->
            now.minusMonths(i.toLong()).format(formatter)
        }
    }
}
