package com.easyfamily.ui.finance

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.easyfamily.ui.theme.AppPalette

/** “我的 / 某某的”切换。没有人把财务分享给我时不显示。 */
@Composable
fun FinanceOwnerTabs(sharedBy: String?, shared: Boolean, onChange: (Boolean) -> Unit) {
    if (sharedBy == null) return
    Column(modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
        TabRow(
            selectedTabIndex = if (shared) 1 else 0,
            containerColor = AppPalette.Surface,
            contentColor = AppPalette.Coral
        ) {
            Tab(selected = !shared, onClick = { onChange(false) }, text = { Text("我的") })
            Tab(selected = shared, onClick = { onChange(true) }, text = { Text("${sharedBy}的") })
        }
        if (shared) {
            Text(
                "${sharedBy}分享给你查看，不能修改",
                fontSize = 12.sp,
                color = AppPalette.TextSecondary,
                modifier = Modifier.padding(top = 6.dp)
            )
        }
    }
}
