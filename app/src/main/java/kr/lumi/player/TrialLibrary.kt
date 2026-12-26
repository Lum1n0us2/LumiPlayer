package kr.lumi.player

import android.content.SharedPreferences
import android.graphics.BitmapFactory
import android.text.format.DateUtils
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

@Composable internal fun TrialLibrary(
    owner: MainActivity, prefs: SharedPreferences, revision: Int, close: () -> Unit
) {
    var query by remember { mutableStateOf("") }
    var favorites by remember { mutableStateOf(false) }
    // An access change invalidates every row and bitmap immediately, including a pending query.
    key(revision) {
        var catalog by remember { mutableStateOf<TrialCatalog?>(null) }
        var failed by remember { mutableStateOf(false) }
        var visible by remember { mutableStateOf<List<TrialCatalog.Entry>?>(null) }
        val scroll = rememberLazyListState()
        LaunchedEffect(Unit) {
            try {
                catalog = withContext(Dispatchers.Default) { TrialCatalog(owner.trialRows(), prefs) }
            } catch (denied: SecurityException) {
                failed = true
            }
        }
        LaunchedEffect(catalog, query, favorites) {
            val source = catalog ?: return@LaunchedEffect
            val input = query
            val onlyFavorites = favorites
            if (input.isNotEmpty()) delay(110)
            visible = withContext(Dispatchers.Default) { source.search(input, onlyFavorites) }
            scroll.scrollToItem(0)
        }
        Column(Modifier.fillMaxSize()) {
            OutlinedTextField(query, { query = it }, modifier = Modifier.fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp), singleLine = true,
                label = { Text("파일명 또는 폴더명 검색") })
            val results = visible
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { favorites = !favorites }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(if (favorites) "전체 보기" else "즐겨찾기만")
                }
                Spacer(Modifier.weight(1f))
                if (results != null) Text("${results.size}개 · 최신순", Modifier.padding(end = 8.dp),
                    style = MaterialTheme.typography.body2)
            }
            when {
                failed -> Text("기존 화면에서 동영상 접근 권한을 확인하세요.", Modifier.padding(16.dp))
                results == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                results.isEmpty() -> Text(when {
                    query.isNotBlank() -> "검색 결과가 없습니다."
                    favorites -> "즐겨찾기에 추가한 동영상이 없습니다."
                    else -> "동영상이 없습니다. 기존 화면에서 접근 권한을 확인하세요."
                }, Modifier.padding(16.dp))
                else -> LazyColumn(state = scroll, modifier = Modifier.weight(1f)) {
                    items(results, key = { it.id }) { row ->
                        TrialVideo(owner, prefs, row) {
                            close()
                            owner.playTrial(row.id, results.map { it.id })
                        }
                    }
                }
            }
        }
    }
}

@Composable private fun TrialVideo(
    owner: MainActivity, prefs: SharedPreferences, row: TrialCatalog.Entry, play: () -> Unit
) {
    val status = PlaybackHistory.status(prefs, row.id)
    val position = PlaybackHistory.position(prefs, row.id)
    val summary = buildList {
        if (row.favorite) add("즐겨찾기")
        if (status == PlaybackHistory.COMPLETE) add("시청 완료")
        else if (position > 0) add(DateUtils.formatElapsedTime(position / 1000L) + "까지 시청")
        if (row.seconds > 0) add(DateUtils.formatElapsedTime(row.seconds.toLong()))
    }
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = "재생", onClick = play)
        .padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.width(96.dp).clip(RoundedCornerShape(8.dp))) {
            TrialThumbnail(owner, row.id)
            if (position > 0 && row.seconds > 0) LinearProgressIndicator(
                progress = (position / 1000f / row.seconds).coerceIn(0f, 1f),
                modifier = Modifier.fillMaxWidth().height(3.dp))
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(row.name, maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
            if (summary.isNotEmpty()) Text(summary.joinToString(" · "), color = MaterialTheme.colors.primary,
                style = MaterialTheme.typography.caption)
            if (row.path.isNotEmpty()) Text(row.path, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colors.onSurface.copy(alpha = .7f), style = MaterialTheme.typography.caption)
        }
    }
}

// The same bounded native cache serves the legacy screens. Acquiring a permit is
// cancellable so rapidly scrolled-away rows don't queue up unbounded decode jobs.
private val thumbnailSlots = Semaphore(2)

@Composable private fun TrialThumbnail(owner: MainActivity, id: String) {
    val bitmap by produceState<ImageBitmap?>(initialValue = null, id) {
        value = thumbnailSlots.withPermit {
            withContext(Dispatchers.IO) {
                try {
                    owner.trialThumbnail(id)?.let { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() }
                } catch (failed: RuntimeException) { null }
                catch (unavailable: OutOfMemoryError) { null }
            }
        }
    }
    Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(MaterialTheme.colors.onSurface.copy(alpha = .09f)),
        contentAlignment = Alignment.Center) {
        val ready = bitmap
        if (ready == null) Text("▶", color = MaterialTheme.colors.primary)
        else Image(ready, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    }
}
