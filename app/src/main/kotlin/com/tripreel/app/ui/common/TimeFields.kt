package com.tripreel.app.ui.common

import androidx.compose.ui.unit.dp
import android.app.TimePickerDialog
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.tripreel.core.model.formatClock

/** 每天最早出发、最晚到达（null = 不限）。 */
@Composable
fun DayTimesRow(start: Int, end: Int?, onChange: (start: Int, end: Int?) -> Unit) {
    val context = LocalContext.current
    fun pick(initial: Int, done: (Int) -> Unit) =
        TimePickerDialog(context, { _, h, m -> done(h * 60 + m) }, initial / 60, initial % 60, true).show()
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        OutlinedButton(onClick = { pick(start) { onChange(it, end) } }, modifier = Modifier.weight(1f)) {
            Text("最早出发 ${formatClock(start)}")
        }
        OutlinedButton(onClick = { pick(end ?: 20 * 60) { onChange(start, it) } }, modifier = Modifier.weight(1f)) {
            Text("最晚到达 ${end?.let(::formatClock) ?: "不限"}")
        }
        if (end != null) TextButton(onClick = { onChange(start, null) }) { Text("清除") }
    }
}
