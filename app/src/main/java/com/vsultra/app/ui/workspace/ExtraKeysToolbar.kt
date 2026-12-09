package com.vsultra.app.ui.workspace

import android.os.SystemClock
import android.view.KeyEvent
import android.webkit.WebView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vsultra.app.R
import com.vsultra.app.ui.theme.JetBrainsMonoFamily
import org.json.JSONObject

data class ExtraKeySpec(
    val id: String,
    val label: String,
    val textValue: String? = null,
    val androidKeyCode: Int? = null,
    val isModifier: Boolean = false,
)

object ExtraKeysCatalog {
    val defaultKeys: List<ExtraKeySpec> = listOf(
        ExtraKeySpec("esc", "ESC", androidKeyCode = KeyEvent.KEYCODE_ESCAPE),
        ExtraKeySpec("tab", "TAB", textValue = "\t", androidKeyCode = KeyEvent.KEYCODE_TAB),
        ExtraKeySpec("ctrl", "CTRL", isModifier = true),
        ExtraKeySpec("alt", "ALT", isModifier = true),
        ExtraKeySpec("lbrace", "{", textValue = "{"),
        ExtraKeySpec("rbrace", "}", textValue = "}"),
        ExtraKeySpec("lbracket", "[", textValue = "["),
        ExtraKeySpec("rbracket", "]", textValue = "]"),
        ExtraKeySpec("lparen", "(", textValue = "("),
        ExtraKeySpec("rparen", ")", textValue = ")"),
        ExtraKeySpec("pipe", "|", textValue = "|"),
        ExtraKeySpec("slash", "/", textValue = "/"),
        ExtraKeySpec("backslash", "\\", textValue = "\\"),
    )
}

object WebViewKeyInjector {
    /**
     * Dispatches key events cleanly into the active WebView (native KeyEvent for special keys plus
     * JS KeyboardEvent / insertText so both Monaco Editor and xterm.js receive symbol and modifier keys).
     */
    fun injectKey(
        webView: WebView?,
        key: ExtraKeySpec,
        ctrlArmed: Boolean,
        altArmed: Boolean,
    ) {
        if (webView == null) return
        webView.post {
            val now = SystemClock.uptimeMillis()
            val metaState = (if (ctrlArmed) KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON else 0) or
                (if (altArmed) KeyEvent.META_ALT_ON or KeyEvent.META_ALT_LEFT_ON else 0)

            val nativeCode = key.androidKeyCode
            if (nativeCode != null && !ctrlArmed && !altArmed) {
                webView.dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, nativeCode, 0, metaState))
                webView.dispatchKeyEvent(KeyEvent(now, now + 10, KeyEvent.ACTION_UP, nativeCode, 0, metaState))
            }

            val jsKey = when (key.id) {
                "esc" -> "Escape"
                "tab" -> "Tab"
                else -> key.textValue ?: key.label
            }
            val codeName = when (key.id) {
                "esc" -> "Escape"
                "tab" -> "Tab"
                else -> jsKey
            }
            val quotedKey = JSONObject.quote(jsKey)
            val quotedCode = JSONObject.quote(codeName)
            val textLiteral = JSONObject.quote(key.textValue ?: "")
            val js = """
                (function() {
                  var target = document.activeElement || document.body;
                  if (!target) return;
                  var opts = {
                    key: $quotedKey,
                    code: $quotedCode,
                    ctrlKey: $ctrlArmed,
                    altKey: $altArmed,
                    bubbles: true,
                    cancelable: true
                  };
                  target.dispatchEvent(new KeyboardEvent('keydown', opts));
                  if ($textLiteral.length > 0 && !$ctrlArmed && !$altArmed) {
                    var ok = false;
                    try { ok = document.execCommand('insertText', false, $textLiteral); } catch (e) {}
                    if (!ok && (target.tagName === 'TEXTAREA' || target.tagName === 'INPUT')) {
                      var s = target.selectionStart || 0;
                      var e = target.selectionEnd || 0;
                      var v = target.value || '';
                      target.value = v.slice(0, s) + $textLiteral + v.slice(e);
                      target.selectionStart = target.selectionEnd = s + $textLiteral.length;
                      target.dispatchEvent(new Event('input', { bubbles: true }));
                    }
                  }
                  target.dispatchEvent(new KeyboardEvent('keyup', opts));
                })();
            """.trimIndent()
            webView.evaluateJavascript(js, null)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ExtraKeysToolbar(
    expanded: Boolean,
    ctrlArmed: Boolean,
    altArmed: Boolean,
    onToggleExpanded: () -> Unit,
    onKeyPressed: (ExtraKeySpec) -> Unit,
    modifier: Modifier = Modifier,
) {
    val toggleCd = stringResource(R.string.cd_toggle_extra_keys)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime)),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // Slim collapsible handle tab pinned cleanly at the bottom without obscuring VS Code UI
        Surface(
            modifier = Modifier
                .clip(RoundedCornerShape(topStart = 10.dp, topEnd = 10.dp))
                .clickable(onClick = onToggleExpanded)
                .semantics { contentDescription = toggleCd }
                .testTag("extra_keys_toggle"),
            color = Color(0xE6161B22),
            border = BorderStroke(1.dp, Color(0xFF30363D)),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(
                    imageVector = if (expanded) Icons.Rounded.KeyboardArrowDown else Icons.Rounded.KeyboardArrowUp,
                    contentDescription = null,
                    tint = Color(0xFF8B949E),
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = if (expanded) "KEYS" else "EXTRA KEYS",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = JetBrainsMonoFamily,
                        fontSize = 10.sp,
                        letterSpacing = 0.8.sp,
                    ),
                    color = Color(0xFFB1BAC4),
                )
            }
        }

        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically(),
            exit = shrinkVertically(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xF20D1117))
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 6.dp, vertical = 4.dp)
                    .testTag("extra_keys_bar"),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ExtraKeysCatalog.defaultKeys.forEach { keySpec ->
                    val isActiveModifier = (keySpec.id == "ctrl" && ctrlArmed) || (keySpec.id == "alt" && altArmed)
                    Surface(
                        modifier = Modifier
                            .defaultMinSize(minWidth = 42.dp, minHeight = 36.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .clickable { onKeyPressed(keySpec) }
                            .testTag("extra_key_${keySpec.id}"),
                        color = if (isActiveModifier) MaterialTheme.colorScheme.primary else Color(0xFF21262D),
                        border = BorderStroke(
                            1.dp,
                            if (isActiveModifier) MaterialTheme.colorScheme.primary else Color(0xFF30363D),
                        ),
                    ) {
                        Box(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = keySpec.label,
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontFamily = JetBrainsMonoFamily,
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 11.sp,
                                ),
                                color = if (isActiveModifier) MaterialTheme.colorScheme.onPrimary else Color(0xFFE6EDF3),
                            )
                        }
                    }
                }
            }
        }
    }
}
