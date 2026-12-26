package kr.lumi.player

import android.content.SharedPreferences
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.edit

@Composable internal fun TrialSettings(prefs: SharedPreferences, theme: Int, setTheme: (Int) -> Unit) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
        Heading("일반")
        Choice("테마", listOf("시스템 설정", "라이트", "다크", "OLED 블랙"), theme) {
            prefs.edit { putInt("theme", it) }
            setTheme(it)
        }
        val delays = listOf(2, 3, 5, 10, 0)
        Choice("조작 버튼 자동 숨김", delays.map { if (it == 0) "계속 표시" else "${it}초" },
            delays.indexOf(BasicLibrary.hideDelay(prefs))) {
            prefs.edit { putInt("hideDelay", delays[it]) }
        }
        Heading("목록")
        Option(prefs, "autoResume", "자동 이어보기")
        Option(prefs, "autoNext", "다음 영상 자동 재생", default = true)
        Option(prefs, "backgroundAudio", "백그라운드 오디오 재생")
        Option(prefs, "resumeAfterInterruption", "오디오 중단 후 자동 재개")
        Heading("재생 및 제스처")
        for (gesture in Controls.Gesture.values()) {
            val labels = gesture.choices.map {
                when (it) {
                    "seek" -> "좌우 이동"
                    "toggle" -> "재생/일시 정지"
                    "boost" -> "2배속"
                    else -> "끄기"
                }
            }
            Choice(gesture.title, labels, gesture.choices.indexOf(gesture.setting(prefs))) {
                prefs.edit { putString(gesture.key, gesture.choices[it]) }
            }
        }
        Choice("이동 간격", Controls.INTERVALS.map { "${it}초" },
            Controls.INTERVALS.indexOf(Controls.seekSeconds(prefs))) {
            prefs.edit { putInt("seekSeconds", Controls.INTERVALS[it]) }
        }
        val speeds = (1..16).map { it * .25f }
        Choice("기본 재생 속도", speeds.map { it.toString().removeSuffix(".0") + "×" },
            speeds.indexOf(Controls.defaultSpeed(prefs))) {
            prefs.edit { putFloat("defaultSpeed", speeds[it]) }
        }
        val locked = prefs.getBoolean("appLock", false)
        Option(prefs, "autoPip", if (locked) "자동 PiP · 앱 잠금 중 사용 불가" else "홈 이동 시 자동 PiP",
            enabled = !locked)
        Text("영상에서 재생 옵션을 열면 새 조작 화면도 체험할 수 있습니다.",
            Modifier.padding(vertical = 18.dp), style = MaterialTheme.typography.body2)
    }
}

@Composable private fun Heading(label: String) {
    Text(label, Modifier.padding(top = 20.dp, bottom = 6.dp).semantics { heading() },
        fontWeight = FontWeight.SemiBold, color = MaterialTheme.colors.primary)
}

@Composable private fun Option(
    prefs: SharedPreferences, key: String, title: String, default: Boolean = false, enabled: Boolean = true
) {
    var stored by remember(key) { mutableStateOf(prefs.getBoolean(key, default)) }
    Row(Modifier.fillMaxWidth().heightIn(min = 54.dp)
        .toggleable(stored, enabled = enabled, role = Role.Switch) {
            prefs.edit { putBoolean(key, it) }
            stored = prefs.getBoolean(key, default)
        }, verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f))
        Switch(stored, null, enabled = enabled)
    }
    Divider()
}

@Composable private fun Choice(
    title: String, choices: List<String>, initial: Int, commit: (Int) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    var selected by remember { mutableIntStateOf(initial.coerceIn(choices.indices)) }
    Row(Modifier.fillMaxWidth().heightIn(min = 54.dp)
        .clickable(role = Role.Button) { expanded = !expanded }, verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1.35f))
        Text(choices[selected] + if (expanded) "  ▴" else "  ▾", Modifier.weight(1f),
            textAlign = androidx.compose.ui.text.style.TextAlign.End, color = MaterialTheme.colors.primary)
    }
    if (expanded) Column(Modifier.selectableGroup()) {
        choices.forEachIndexed { index, choice ->
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .selectable(index == selected, role = Role.RadioButton) {
                    commit(index)
                    selected = index
                    expanded = false
                }, verticalAlignment = Alignment.CenterVertically) {
                RadioButton(index == selected, null)
                Text(choice)
            }
        }
    }
    Divider()
}
