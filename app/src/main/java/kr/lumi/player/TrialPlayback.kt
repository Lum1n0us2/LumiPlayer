package kr.lumi.player

import android.text.format.DateUtils
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import java.util.Locale

private fun precise(ms: Int) = DateUtils.formatElapsedTime(ms / 1000L) + String.format(Locale.ROOT, ".%03d", ms % 1000)

@Composable internal fun TrialPlayback(
    menu: PlaybackMenu, service: PlaybackService, revision: Int, close: () -> Unit
) {
    val owner = menu.owner
    val prefs = remember { Records.open(owner) }
    val marks = remember(revision) { menu.trialMarks() }
    var position by remember { mutableIntStateOf(service.framePosition()) }
    var playing by remember { mutableStateOf(service.playing()) }
    var scrub by remember { mutableStateOf<Float?>(null) }
    val duration = service.duration().coerceAtLeast(0)
    val step = Controls.seekSeconds(prefs)
    LaunchedEffect(service) {
        while (owner.canCapture()) {
            position = service.framePosition().coerceIn(0, duration)
            playing = service.playing()
            delay(200)
        }
    }
    fun seek(ms: Int) = owner.command("seek", ms.toDouble())
    fun jump(fraction: Float) = seek(Controls.seekTarget(prefs, service.framePosition(), duration, fraction))
    Column {
        TrialHeader("재생 조작", close)
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
            val time = scrub?.toInt() ?: position
            Text(precise(time) + " / " + DateUtils.formatElapsedTime(duration / 1000L),
                style = MaterialTheme.typography.body2, modifier = Modifier.align(Alignment.CenterHorizontally))
            Slider(value = time.toFloat(), onValueChange = { scrub = it },
                enabled = duration > 0, valueRange = 0f..maxOf(1f, duration.toFloat()),
                onValueChangeFinished = {
                    scrub?.let { seek(it.toInt()) }
                    scrub = null
                }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton({ jump(0f) }, Modifier.weight(1f).heightIn(min = 48.dp)) { Text("${step}초 전") }
                Button({ owner.command(if (service.playing()) "pause" else "resume", 0.0) },
                    Modifier.weight(1.4f).heightIn(min = 48.dp)) {
                    Text(if (playing) "일시 정지" else "재생")
                }
                TextButton({ jump(1f) }, Modifier.weight(1f).heightIn(min = 48.dp)) { Text("${step}초 후") }
            }
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                TextButton(menu::addBookmark, Modifier.heightIn(min = 48.dp)) {
                    Text(if (service.temporary()) "임시 북마크 추가" else "북마크 추가")
                }
                if (!playing) {
                    TextButton({ owner.command("frame", -1.0) }, Modifier.heightIn(min = 48.dp)) { Text("이전 프레임") }
                    TextButton({ owner.command("frame", 1.0) }, Modifier.heightIn(min = 48.dp)) { Text("다음 프레임") }
                }
            }
            if (marks.isNotEmpty()) {
                Text("북마크 편집", color = MaterialTheme.colors.onSurface.copy(alpha = .8f),
                    style = MaterialTheme.typography.caption)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(marks, key = { it.ms }) { mark ->
                        OutlinedButton({ menu.editTrialMark(mark) }, Modifier.widthIn(max = 224.dp).heightIn(min = 48.dp)) {
                            Text(precise(mark.ms) + "  " + mark.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}
