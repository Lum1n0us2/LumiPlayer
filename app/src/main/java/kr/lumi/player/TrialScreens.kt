package kr.lumi.player

import android.content.SharedPreferences
import android.graphics.Color as AndroidColor
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentDialog
import androidx.core.graphics.drawable.toDrawable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/**
 * Trials never replace the library, player surface, or queue. Opening a trial is
 * explicit each time, so a user can return to just that screen's existing UI.
 * ComponentDialog owns the Compose lifecycle even on the original Activity.
 */
internal object TrialScreens {
    private class Session(val owner: MainActivity, val dialog: ComponentDialog) {
        var revision by mutableIntStateOf(0)
    }
    // All entry points run on the main thread. Only retain a session while it is visible.
    private var current: Session? = null

    @JvmStatic fun dismiss(owner: MainActivity) {
        current?.takeIf { it.owner === owner }?.dialog?.dismiss()
    }

    @JvmStatic fun rowsChanged(owner: MainActivity) {
        current?.takeIf { it.owner === owner }?.let { it.revision++ }
    }

    @JvmStatic fun open(owner: MainActivity) {
        val prefs = Records.open(owner)
        launch(owner, false, false, owner::trialChanged) { session ->
            TrialHome(owner, prefs, session.revision, session.dialog::dismiss)
        }
    }

    @JvmStatic fun player(menu: PlaybackMenu, service: PlaybackService) {
        if (!menu.owner.canCapture() || current != null) return
        menu.hideForTrial()
        launch(menu.owner, true, service.privatePlayback(), menu::returnFromTrial) { session ->
            TrialTheme(2) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                    Surface(
                        modifier = Modifier.fillMaxWidth().heightIn(max = 348.dp),
                        color = Color(0xF2191E28), contentColor = MaterialTheme.colors.onSurface,
                        shape = RoundedCornerShape(20.dp)
                    ) {
                        TrialPlayback(menu, service, session.revision, session.dialog::dismiss)
                    }
                }
            }
        }
    }

    private fun launch(
        owner: MainActivity, player: Boolean, privatePlayback: Boolean, closed: () -> Unit,
        body: @Composable (Session) -> Unit
    ) {
        if (owner.isFinishing || owner.isDestroyed || PrivacyGate.locked(owner) || current != null) {
            if (player) closed()
            return
        }
        val dialog = ComponentDialog(owner, android.R.style.Theme_Material_Dialog_NoActionBar)
        val session = Session(owner, dialog)
        val window = requireNotNull(dialog.window)
        val parent = owner.window.decorView
        val density = owner.resources.displayMetrics.density
        fun dp(size: Int) = (density * size).roundToInt()
        fun fit() {
            owner.fitSheet(window, minOf(dp(if (player) 580 else 680), parent.width - dp(24)),
                minOf(dp(860), parent.height - dp(48)))
        }
        val resize = View.OnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            if (r-l != or-ol || b-t != ob-ot) fit()
        }
        fun release() {
            if (current !== session) return
            current = null
            parent.removeOnLayoutChangeListener(resize)
            if (!owner.isDestroyed && !owner.isFinishing) closed()
        }
        current = session
        try {
            if (privatePlayback || PrivacyGate.enabled(owner))
                window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            window.setBackgroundDrawable(AndroidColor.TRANSPARENT.toDrawable())
            window.setDimAmount(if (player) 0f else .34f)
            // Android 8–10 need resize for the search keyboard on floating windows.
            @Suppress("DEPRECATION")
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            dialog.setContentView(ComposeView(owner).apply { setContent { body(session) } })
            dialog.setOnDismissListener { release() }
            dialog.show()
            parent.addOnLayoutChangeListener(resize)
            fit()
        } catch (failure: RuntimeException) {
            dialog.dismiss()
            release()
            Toast.makeText(owner, "새 화면을 열 수 없어 기존 화면으로 돌아갑니다.", Toast.LENGTH_SHORT).show()
        }
    }
}

@Composable private fun TrialTheme(theme: Int, content: @Composable () -> Unit) {
    val dark = theme >= 2 || theme == 0 && isSystemInDarkTheme()
    val ink = Color(0xFF1A1A1A)
    val accent = if (dark) Color(0xFF90BFFF) else Color(0xFF005CE6)
    val paper = if (theme == 3) Color.Black else Color(0xFF191E28)
    val colors = if (dark) darkColors(primary = accent, secondary = accent, surface = paper,
        background = paper, onPrimary = ink, onSecondary = ink)
    else lightColors(primary = accent, secondary = accent, onSurface = ink, onBackground = ink,
        onPrimary = Color.White, onSecondary = Color.White)
    MaterialTheme(colors = colors, content = content)
}

@Composable internal fun TrialHeader(title: String, close: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.h6, fontWeight = FontWeight.SemiBold)
        TextButton(onClick = close, modifier = Modifier.heightIn(min = 48.dp)) { Text("기존 화면") }
    }
}

@Composable private fun TrialHome(
    owner: MainActivity, prefs: SharedPreferences, revision: Int, close: () -> Unit
) {
    var tab by remember { mutableIntStateOf(0) }
    var theme by remember { mutableIntStateOf(prefs.getInt("theme", 0)) }
    TrialTheme(theme) {
        Surface(Modifier.fillMaxSize(), shape = RoundedCornerShape(20.dp)) {
            Column {
                TrialHeader("새 화면 체험", close)
                TabRow(selectedTabIndex = tab, backgroundColor = MaterialTheme.colors.surface,
                    contentColor = MaterialTheme.colors.primary) {
                    listOf("설정", "동영상 목록").forEachIndexed { index, label ->
                        Tab(tab == index, { tab = index }, text = { Text(label) })
                    }
                }
                if (tab == 0) TrialSettings(prefs, theme) { theme = it }
                else TrialLibrary(owner, prefs, revision, close)
            }
        }
    }
}
