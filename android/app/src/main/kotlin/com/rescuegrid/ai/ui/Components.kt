package com.rescuegrid.ai.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.rescuegrid.ai.R

enum class Tone { NEUTRAL, INFO, SAFE, WARNING, DANGER }

/** Container and content colour for a tone. */
@Composable
fun Tone.colors(): Pair<Color, Color> {
    val s = LocalStatus.current
    return when (this) {
        Tone.NEUTRAL -> s.neutralContainer to s.muted
        Tone.INFO -> s.infoContainer to s.info
        Tone.SAFE -> s.safeContainer to s.safe
        Tone.WARNING -> s.warningContainer to s.warning
        Tone.DANGER -> s.dangerContainer to s.danger
    }
}

@Composable
fun AppIcon(@DrawableRes id: Int, description: String? = null, modifier: Modifier = Modifier, tint: Color? = null) {
    Icon(
        painterResource(id), description, modifier,
        tint ?: androidx.compose.material3.LocalContentColor.current,
    )
}

// ---------------------------------------------------------------------- page structure

/** A screen with a title, readable width on tablets, and an optional back arrow. */
@Composable
fun Screen(
    title: String,
    onBack: (() -> Unit)? = null,
    maxWidth: Dp = 720.dp,
    actions: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = maxWidth).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = Space.l, vertical = Space.m),
            verticalArrangement = Arrangement.spacedBy(Space.m),
        ) {
            ScreenTitle(title, onBack, actions)
            content()
            Spacer(Modifier.size(Space.l))
        }
    }
}

@Composable
fun ScreenTitle(title: String, onBack: (() -> Unit)? = null, actions: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        if (onBack != null) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
            }
        }
        Text(
            title, style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.weight(1f).semantics { heading() },
        )
        actions()
    }
}

@Composable
fun SectionTitle(text: String, action: String? = null, onAction: () -> Unit = {}) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            text, style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.weight(1f).padding(top = Space.s).semantics { heading() },
        )
        if (action != null) TextButton(onClick = onAction) { Text(action) }
    }
}

/** The one card style: flat surface, hairline border; a tone tints it for status. */
@Composable
fun Panel(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    tone: Tone? = null,
    padding: Dp = Space.l,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = tone?.colors()
    Surface(
        modifier = modifier.fillMaxWidth()
            .clip(MaterialTheme.shapes.large)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier),
        shape = MaterialTheme.shapes.large,
        color = colors?.first ?: MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, colors?.second?.copy(alpha = 0.35f) ?: MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.padding(padding), verticalArrangement = Arrangement.spacedBy(Space.s), content = content)
    }
}

@Composable
fun Muted(text: String, modifier: Modifier = Modifier, align: TextAlign? = null) = Text(
    text, modifier = modifier, style = MaterialTheme.typography.bodyMedium,
    color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = align,
)

// ---------------------------------------------------------------------- status

/** Short status with a dot; the words carry the meaning, the colour only helps. */
@Composable
fun StatusPill(text: String, tone: Tone, modifier: Modifier = Modifier, @DrawableRes icon: Int? = null) {
    val (container, content) = tone.colors()
    Surface(modifier, shape = CircleShape, color = container) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) AppIcon(icon, modifier = Modifier.size(14.dp), tint = content)
            else Box(Modifier.size(8.dp).background(content, CircleShape))
            Spacer(Modifier.width(6.dp))
            Text(text, style = MaterialTheme.typography.labelMedium, color = content)
        }
    }
}

@Composable
fun Banner(
    text: String,
    tone: Tone = Tone.INFO,
    modifier: Modifier = Modifier,
    action: String? = null,
    onAction: () -> Unit = {},
    onDismiss: (() -> Unit)? = null,
) {
    val (container, content) = tone.colors()
    Surface(modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, color = container) {
        Row(Modifier.padding(start = Space.m), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text, Modifier.weight(1f).padding(vertical = 10.dp),
                style = MaterialTheme.typography.bodyMedium, color = content,
            )
            if (action != null) TextButton(onClick = onAction) { Text(action, color = content) }
            if (onDismiss != null) {
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.dismiss), tint = content)
                }
            } else Spacer(Modifier.width(Space.m))
        }
    }
}

@Composable
fun EmptyState(@DrawableRes icon: Int, title: String, body: String = "", modifier: Modifier = Modifier) {
    Column(
        modifier.fillMaxWidth().padding(vertical = Space.xl, horizontal = Space.l),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(Space.s),
    ) {
        AppIcon(icon, modifier = Modifier.size(40.dp), tint = LocalStatus.current.muted)
        Text(title, style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center)
        if (body.isNotBlank()) Muted(body, align = TextAlign.Center)
    }
}

// ---------------------------------------------------------------------- buttons and inputs

@Composable
fun PrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier.fillMaxWidth(),
    enabled: Boolean = true,
    @DrawableRes icon: Int? = null,
) {
    Button(
        onClick = onClick, enabled = enabled, modifier = modifier.heightIn(min = 52.dp),
        shape = MaterialTheme.shapes.medium,
    ) { ButtonLabel(text, icon) }
}

@Composable
fun SecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier.fillMaxWidth(),
    enabled: Boolean = true,
    @DrawableRes icon: Int? = null,
) {
    OutlinedButton(
        onClick = onClick, enabled = enabled, modifier = modifier.heightIn(min = 48.dp),
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
    ) { ButtonLabel(text, icon) }
}

@Composable
fun EmergencyButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier.fillMaxWidth(),
    enabled: Boolean = true,
    @DrawableRes icon: Int? = null,
) {
    val haptics = LocalHapticFeedback.current
    Button(
        onClick = { haptics.performHapticFeedback(HapticFeedbackType.LongPress); onClick() },
        enabled = enabled, modifier = modifier.heightIn(min = 60.dp), shape = MaterialTheme.shapes.medium,
        colors = ButtonDefaults.buttonColors(containerColor = EmergencyRed, contentColor = Color.White),
    ) { ButtonLabel(text, icon) }
}

@Composable
private fun ButtonLabel(text: String, @DrawableRes icon: Int?) {
    if (icon != null) {
        AppIcon(icon, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(Space.s))
    }
    Text(text, style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.Center)
}

@Composable
fun Field(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier.fillMaxWidth(),
    singleLine: Boolean = true,
    minLines: Int = 1,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    trailingIcon: (@Composable () -> Unit)? = null,
    supporting: String? = null,
) {
    OutlinedTextField(
        value, onValueChange, modifier = modifier, label = { Text(label) }, singleLine = singleLine,
        minLines = minLines, keyboardOptions = keyboardOptions, keyboardActions = keyboardActions,
        visualTransformation = visualTransformation, trailingIcon = trailingIcon,
        supportingText = supporting?.let { { Text(it) } }, shape = MaterialTheme.shapes.medium,
    )
}

/** Chips that wrap onto new lines; nothing is ever hidden off the side of the screen. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun <T> Choices(options: List<Pair<T, String>>, selected: T?, onSelect: (T) -> Unit, modifier: Modifier = Modifier) {
    FlowRow(
        modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(Space.s),
    ) {
        options.forEach { (value, label) ->
            FilterChip(
                selected = selected == value, onClick = { onSelect(value) }, label = { Text(label) },
                modifier = Modifier.heightIn(min = 40.dp),
            )
        }
    }
}

/** Buttons that wrap instead of overflowing. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Wrap(modifier: Modifier = Modifier, alignment: Alignment.Horizontal = Alignment.Start, content: @Composable () -> Unit) {
    FlowRow(
        modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(Space.s, alignment),
        verticalArrangement = Arrangement.spacedBy(Space.xs),
    ) { content() }
}

@Composable
fun Stepper(value: Int, onValueChange: (Int) -> Unit, label: String, range: IntRange = 1..99) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
        val less = stringResource(R.string.decrease)
        val more = stringResource(R.string.increase)
        OutlinedButton(
            onClick = { if (value > range.first) onValueChange(value - 1) },
            modifier = Modifier.size(52.dp).semantics { contentDescriptionOf(less) },
            contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
        ) { Text("−", style = MaterialTheme.typography.headlineSmall) }
        Text(
            "$value", Modifier.widthIn(min = 56.dp), style = MaterialTheme.typography.headlineSmall,
            textAlign = TextAlign.Center,
        )
        OutlinedButton(
            onClick = { if (value < range.last) onValueChange(value + 1) },
            modifier = Modifier.size(52.dp).semantics { contentDescriptionOf(more) },
            contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
        ) { Text("+", style = MaterialTheme.typography.headlineSmall) }
    }
}

private fun androidx.compose.ui.semantics.SemanticsPropertyReceiver.contentDescriptionOf(text: String) {
    this[androidx.compose.ui.semantics.SemanticsProperties.ContentDescription] = listOf(text)
}

@Composable
fun ConfirmDialog(
    title: String,
    body: String,
    confirm: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) { Text(body) } },
        confirmButton = { TextButton(onClick = onConfirm) { Text(confirm) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.back)) } },
    )
}

// ---------------------------------------------------------------------- settings rows and tiles

@Composable
fun SettingsGroup(title: String? = null, content: @Composable ColumnScope.() -> Unit) {
    if (title != null) {
        Text(
            title, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = Space.xs, top = Space.s).semantics { heading() },
        )
    }
    Panel(padding = 0.dp) { Column(content = content) }
}

@Composable
fun SettingsRow(
    @DrawableRes icon: Int,
    title: String,
    subtitle: String = "",
    divider: Boolean = true,
    onClick: (() -> Unit)? = null,
    trailing: @Composable (() -> Unit)? = null,
) {
    Row(
        Modifier.fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .heightIn(min = 60.dp).padding(horizontal = Space.l, vertical = Space.s),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppIcon(icon, modifier = Modifier.size(22.dp), tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(Space.l))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (subtitle.isNotBlank()) Muted(subtitle)
        }
        Spacer(Modifier.width(Space.s))
        if (trailing != null) trailing()
        else if (onClick != null) {
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = LocalStatus.current.muted)
        }
    }
    if (divider) HorizontalDivider(Modifier.padding(start = 54.dp), color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable
fun SwitchRow(
    @DrawableRes icon: Int,
    title: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    subtitle: String = "",
    divider: Boolean = true,
) {
    SettingsRow(icon, title, subtitle, divider, onClick = { onChange(!checked) }) {
        Switch(checked, onChange)
    }
}

class Action(
    @DrawableRes val icon: Int,
    val label: String,
    val tone: Tone = Tone.INFO,
    val badge: String? = null,
    val onClick: () -> Unit,
)

/** Large labelled targets in an even grid: 2 across on a phone, more when there is room. */
@Composable
fun ActionGrid(actions: List<Action>, modifier: Modifier = Modifier, minTile: Dp = 104.dp) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val columns = (maxWidth / minTile).toInt().coerceIn(2, 5)
        Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
            actions.chunked(columns).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                    row.forEach { action -> ActionTile(action, Modifier.weight(1f)) }
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
private fun ActionTile(action: Action, modifier: Modifier) {
    val (container, content) = action.tone.colors()
    Panel(modifier, onClick = action.onClick, padding = Space.s) {
        Column(
            Modifier.fillMaxWidth().heightIn(min = 84.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
        ) {
            Surface(shape = CircleShape, color = container) {
                AppIcon(action.icon, modifier = Modifier.padding(10.dp).size(22.dp), tint = content)
            }
            Text(action.label, style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center, maxLines = 3)
            action.badge?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = content) }
        }
    }
}

@Composable
fun StatTile(value: String, label: String, modifier: Modifier = Modifier, tone: Tone = Tone.NEUTRAL, onClick: (() -> Unit)? = null) {
    val (_, content) = tone.colors()
    Panel(modifier, onClick = onClick, padding = Space.m) {
        Text(
            value, style = MaterialTheme.typography.headlineMedium,
            color = if (tone == Tone.NEUTRAL) MaterialTheme.colorScheme.onSurface else content,
        )
        Muted(label)
    }
}

/** Stat tiles in an even grid. */
@Composable
fun StatGrid(stats: List<Triple<String, String, Tone>>, modifier: Modifier = Modifier) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val columns = (maxWidth / 150.dp).toInt().coerceIn(2, 4)
        Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
            stats.chunked(columns).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                    row.forEach { (value, label, tone) -> StatTile(value, label, Modifier.weight(1f), tone) }
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}
