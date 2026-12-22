package app.squigmatch.shared.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.squigmatch.shared.ui.tokens.LocalSmDensity
import app.squigmatch.shared.ui.tokens.LocalSmTokens

/**
 * A panel: the lifted surface a group of controls sits on. Flat: a solid fill with a hairline. Glass: a translucent,
 * blurred fill over the [SmBackdrop] with a light edge. The material comes from the theme.
 * When [opaque] is true (or inside a dialog via [LocalSmInDialog]), Glass renders an opaque surface fill so
 * background content never bleeds through.
 */
@Composable
fun SmPane(
    modifier: Modifier = Modifier,
    contentPadding: Dp = 14.dp,
    spacing: Dp = 0.dp,
    opaque: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val t = LocalSmTokens.current
    val solid = opaque || LocalSmInDialog.current
    val shape = RoundedCornerShape(12.dp)
    val look = if (t.glass && !solid) Modifier.clip(shape).smGlass().border(1.dp, t.glassLine, shape)
    else Modifier.clip(shape).background(t.s1, shape).border(1.dp, if (t.glass && solid) t.line2 else t.line, shape)
    Column(modifier.then(look).padding(contentPadding), Arrangement.spacedBy(spacing), content = content)
}

/** The numbered badge of a step header (22 dp, tinted). */
@Composable
fun SmStepBadge(step: Int, modifier: Modifier = Modifier) {
    val t = LocalSmTokens.current
    Box(
        modifier.size(22.dp).background(t.acs, CircleShape).then(if (t.dark) Modifier else Modifier.border(1.dp, t.acText.copy(alpha = 0.30f), CircleShape)),
        contentAlignment = Alignment.Center) {
        SmText("$step", color = t.onAcs, size = 11.5.sp, weight = FontWeight.Bold)
    }
}

/** A step with its title and an optional control at the end: "3  Measurement  [Re-index]". */
@Composable
fun SmStepHeader(
    title: String,
    modifier: Modifier = Modifier,
    step: Int? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val d = LocalSmDensity.current
    Row(modifier, Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        if (step != null) SmStepBadge(step)
        SmText(title, Modifier.weight(1f, fill = trailing != null), size = if (d.target > 40.dp) 16.sp else 13.5.sp, weight = FontWeight.SemiBold)
        if (trailing != null) trailing()
    }
}
