package br.com.fieldcompanion.ui.components

import br.com.fieldcompanion.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.IconButton
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import br.com.fieldcompanion.ui.theme.Field

/* ---------- shapes & modifiers ---------- */

val RadiusLg = RoundedCornerShape(16.dp)
val RadiusMd = RoundedCornerShape(12.dp)
val RadiusCard = RoundedCornerShape(14.dp)

/** Dashed outline. Used for "not documented" and "planned" states so they never look like normal data. */
fun Modifier.dashedBorder(color: Color, radius: Dp = 12.dp, width: Dp = 1.5.dp): Modifier = drawBehind {
    val w = width.toPx()
    drawRoundRect(
        color = color,
        style = Stroke(width = w, pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f))),
        cornerRadius = CornerRadius(radius.toPx()),
        topLeft = androidx.compose.ui.geometry.Offset(w / 2, w / 2),
        size = androidx.compose.ui.geometry.Size(size.width - w, size.height - w),
    )
}

@Composable
fun Modifier.fieldCard(borderColor: Color = Field.colors.line, background: Color = Field.colors.surface, shape: RoundedCornerShape = RadiusCard): Modifier =
    this.clip(shape).background(background).border(1.dp, borderColor, shape)

/* ---------- text ---------- */

@Composable
fun ScreenTitle(title: String, subtitle: String? = null) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, style = Field.type.title, color = Field.colors.fg, modifier = Modifier.semantics { heading() })
        if (subtitle != null) Text(subtitle, style = Field.type.sub, color = Field.colors.muted)
    }
}

@Composable
fun Eyebrow(text: String, color: Color = Field.colors.muted) {
    Text(text.uppercase(), style = Field.type.eyebrow, color = color)
}

/* ---------- top bar ---------- */

@Composable
fun OnlinePill(online: Boolean, usingSampleData: Boolean, onClick: (() -> Unit)?) {
    val c = Field.colors
    val (bg, fg, label) = if (online) {
        Triple(c.okBg, c.ok, stringResource(if (usingSampleData) R.string.status_sample_data else R.string.status_online))
    } else Triple(c.offBg, c.offFg, stringResource(R.string.status_offline))
    val toggleLabel = stringResource(if (online) R.string.a11y_simulate_offline else R.string.a11y_reconnect)
    val action = if (onClick != null) {
        Modifier.clickable(role = Role.Button, onClickLabel = toggleLabel, onClick = onClick)
    } else Modifier
    Row(
        modifier = Modifier
            .heightIn(min = 36.dp)
            .clip(CircleShape)
            .background(bg)
            .then(action)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(fg))
        Text(label, style = Field.type.caption.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold), color = fg)
    }
}

@Composable
fun OfflineBanner(retry: br.com.fieldcompanion.data.ConnectionRetry? = connectionRetry()) {
    Box(Modifier.fillMaxWidth().background(Field.colors.offBg)) { OfflineBannerRow(retry) }
}

/** Header row: app name on root screens, a back button with the previous screen's name elsewhere. */
@Composable
fun FieldTopBar(
    backLabel: String?,
    onBack: () -> Unit,
    online: Boolean,
    onToggleOnline: (() -> Unit)?,
    onOpenSettings: () -> Unit,
    usingSampleData: Boolean,
) {
    val c = Field.colors
    Column(Modifier.background(c.bg)) {
        if (!online) OfflineBanner()
        Row(
            Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            if (backLabel != null) {
                Row(
                    Modifier
                        .heightIn(min = 44.dp)
                        .clip(RadiusMd)
                        .clickable(role = Role.Button, onClick = onBack)
                        .padding(end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.a11y_back), tint = c.soft, modifier = Modifier.size(22.dp))
                    Text(" $backLabel", style = Field.type.body.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Medium), color = c.soft, maxLines = 1)
                }
            } else {
                Eyebrow(stringResource(R.string.app_name))
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                OnlinePill(online, usingSampleData, onToggleOnline)
                IconButton(onClick = onOpenSettings) {
                    Icon(Icons.Filled.Settings, contentDescription = stringResource(R.string.a11y_settings), tint = c.soft)
                }
            }
        }
    }
}

/* ---------- inputs ---------- */

@Composable
fun SearchField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    mono: Boolean = true,
    height: Dp = 58.dp,
) {
    val c = Field.colors
    var focused by remember { mutableStateOf(false) }
    Row(
        modifier
            .heightIn(min = height)
            .clip(RadiusCard)
            .background(c.surface)
            .border(2.dp, if (focused) c.accent else c.line2, RadiusCard)
            .padding(start = 14.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(Icons.Filled.Search, contentDescription = null, tint = c.muted, modifier = Modifier.size(22.dp))
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (value.isEmpty()) Text(placeholder, style = Field.type.sub, color = c.faint, maxLines = 1)
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = (if (mono) Field.type.mono.copy(fontSize = Field.type.body.fontSize) else Field.type.body).copy(color = c.fg),
                cursorBrush = SolidColor(c.accent),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, imeAction = ImeAction.Search, autoCorrectEnabled = false),
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { contentDescription = placeholder }
                    .onFocusChanged { focused = it.isFocused },
            )
        }
        if (value.isNotEmpty()) {
            Box(
                Modifier.size(36.dp).clip(CircleShape).background(c.surface2).clickable(role = Role.Button) { onValueChange("") },
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.a11y_clear_search), tint = c.soft, modifier = Modifier.size(18.dp)) }
        }
    }
}

/** Pill-shaped dropdown filter, e.g. "All types" / "Switch". */
@Composable
fun FilterPill(
    allLabel: String,
    selected: String?,
    options: List<String>,
    onSelect: (String?) -> Unit,
    accessibilityLabel: String,
) {
    val c = Field.colors
    var open by remember { mutableStateOf(false) }
    val active = selected != null
    Box {
        Row(
            Modifier
                .heightIn(min = 44.dp)
                .clip(CircleShape)
                .background(if (active) c.accentBg else c.surface)
                .border(1.dp, if (active) c.accent else c.line, CircleShape)
                .clickable(role = Role.DropdownList, onClickLabel = accessibilityLabel) { open = true }
                .padding(start = 14.dp, end = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(selected ?: allLabel, style = Field.type.sub.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Medium), color = if (active) c.accentSoft else c.fg)
            Icon(Icons.Filled.ExpandMore, contentDescription = null, tint = if (active) c.accentSoft else c.muted, modifier = Modifier.size(18.dp))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, modifier = Modifier.background(c.surface2)) {
            DropdownMenuItem(text = { Text(allLabel, color = c.fg) }, onClick = { open = false; onSelect(null) })
            options.forEach { o ->
                DropdownMenuItem(text = { Text(o, color = if (o == selected) c.accent else c.fg) }, onClick = { open = false; onSelect(o) })
            }
        }
    }
}

/* ---------- buttons ---------- */

enum class ButtonStyle { Primary, Secondary, Go, Added }

@Composable
fun FieldButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    style: ButtonStyle = ButtonStyle.Secondary,
    enabled: Boolean = true,
) {
    val c = Field.colors
    val (bg, fg, border) = when (style) {
        ButtonStyle.Primary -> Triple(c.accent, c.accentInk, Color.Transparent)
        ButtonStyle.Go -> Triple(c.ok, c.okInk, Color.Transparent)
        ButtonStyle.Added -> Triple(c.okBg, c.ok, c.okLine)
        ButtonStyle.Secondary -> Triple(c.surface, c.fg, c.line2)
    }
    Row(
        modifier
            .heightIn(min = 52.dp)
            .clip(RadiusMd)
            .background(bg)
            .border(1.dp, border, RadiusMd)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
    ) {
        if (icon != null) Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(20.dp))
        Text(text, style = Field.type.button, color = fg, maxLines = 1)
    }
}

/** Square icon-only button (remove, scan, zoom). [label] is read by TalkBack. */
@Composable
fun IconSquareButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 52.dp,
    background: Color = Field.colors.surface,
    tint: Color = Field.colors.soft,
    border: Color = Field.colors.line2,
    enabled: Boolean = true,
) {
    Box(
        modifier
            .size(size)
            .clip(RadiusMd)
            .background(background)
            .border(1.dp, border, RadiusMd)
            .clickable(enabled = enabled, role = Role.Button, onClickLabel = label, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) { Icon(icon, contentDescription = null, tint = if (enabled) tint else tint.copy(alpha = 0.4f), modifier = Modifier.size(22.dp)) }
}

@Composable
fun ButtonRow(content: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), content = content)
}

/* ---------- list rows & states ---------- */

@Composable
fun TypeBadge(code: String, content: (@Composable () -> Unit)? = null) {
    val c = Field.colors
    Box(Modifier.size(46.dp).clip(RoundedCornerShape(10.dp)).background(c.surface2), contentAlignment = Alignment.Center) {
        if (content != null) content() else Text(code, style = Field.type.monoStrong.copy(fontSize = Field.type.small.fontSize), color = c.accent)
    }
}

@Composable
fun ListRow(onClick: () -> Unit, leading: (@Composable () -> Unit)? = null, content: @Composable () -> Unit) {
    val c = Field.colors
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 84.dp)
            .fieldCard()
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (leading != null) leading()
        Box(Modifier.weight(1f)) { content() }
        Icon(Icons.Filled.ChevronRight, contentDescription = null, tint = c.muted, modifier = Modifier.size(20.dp))
    }
}

@Composable
fun EmptyState(text: String) {
    val c = Field.colors
    Box(
        Modifier.fillMaxWidth().dashedBorder(c.line2, 16.dp).padding(horizontal = 18.dp, vertical = 28.dp),
        contentAlignment = Alignment.Center,
    ) { Text(text, style = Field.type.sub, color = c.muted, textAlign = TextAlign.Center) }
}

/** Inline explanation row. [dashed] for data that is missing or deliberately unavailable. */
@Composable
fun NoteRow(text: String, icon: ImageVector? = null, iconTint: Color = Field.colors.muted, dashed: Boolean = true, background: Color = Color.Transparent) {
    val c = Field.colors
    NoteRowFrame(dashed, background) {
        if (icon != null) Icon(icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(20.dp))
        Text(text, style = Field.type.small.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Normal), color = c.soft)
    }
}

/** [NoteRow]'s frame, for notes with more content (e.g. [OfflineNote]'s retry). */
@Composable
internal fun NoteRowFrame(dashed: Boolean = true, background: Color = Color.Transparent, content: @Composable RowScope.() -> Unit) {
    val c = Field.colors
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RadiusMd)
            .background(background)
            .then(if (dashed) Modifier.dashedBorder(c.line2) else Modifier)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        content = content,
    )
}

@Composable
fun StatusChip(text: String, background: Color, foreground: Color) {
    Box(Modifier.heightIn(min = 28.dp).clip(CircleShape).background(background).padding(horizontal = 10.dp), contentAlignment = Alignment.Center) {
        Text(text, style = Field.type.caption.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Bold), color = foreground)
    }
}
