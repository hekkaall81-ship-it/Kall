package com.glassrec.app

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Warna teks dan ikon: hitam pekat. */
val Ink = Color(0xFF0A0A0F)

/** Efek kaca: isian putih tembus pandang, tepi berkilau, bayangan lembut. */
fun Modifier.glass(shape: Shape = RoundedCornerShape(28.dp), strength: Float = 1f): Modifier = this
    .shadow(14.dp, shape, ambientColor = Color(0x22000000), spotColor = Color(0x33000000))
    .clip(shape)
    .background(
        Brush.verticalGradient(
            listOf(
                Color.White.copy(alpha = 0.66f * strength),
                Color.White.copy(alpha = 0.30f * strength)
            )
        )
    )
    .border(
        1.dp,
        Brush.linearGradient(
            listOf(
                Color.White.copy(alpha = 0.95f),
                Color.White.copy(alpha = 0.15f),
                Color.White.copy(alpha = 0.65f)
            )
        ),
        shape
    )

/** Latar bergradasi dengan gumpalan warna yang bergerak pelan di belakang panel kaca. */
@Composable
fun GlassBackdrop(modifier: Modifier = Modifier.fillMaxSize()) {
    val t = rememberInfiniteTransition(label = "backdrop")
    val p by t.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(16000, easing = LinearEasing), RepeatMode.Reverse),
        label = "p"
    )
    Canvas(modifier) {
        drawRect(
            Brush.linearGradient(
                listOf(Color(0xFFD3E3FF), Color(0xFFF2E2FF), Color(0xFFFFE7D8)),
                start = Offset.Zero,
                end = Offset(size.width, size.height)
            )
        )
        fun blob(cx: Float, cy: Float, r: Float, c: Color) {
            drawCircle(
                Brush.radialGradient(listOf(c, Color.Transparent), center = Offset(cx, cy), radius = r),
                radius = r,
                center = Offset(cx, cy)
            )
        }
        val w = size.width
        val h = size.height
        blob(w * (0.15f + 0.35f * p), h * 0.12f, w * 0.75f, Color(0xB37FB0FF))
        blob(w * (0.90f - 0.40f * p), h * 0.48f, w * 0.70f, Color(0x99D58BFF))
        blob(w * (0.25f + 0.30f * p), h * 0.88f, w * 0.80f, Color(0x99FFB48A))
    }
}

@Composable
fun GlassIconButton(
    icon: Int,
    size: Dp = 56.dp,
    iconSize: Dp = 26.dp,
    description: String,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .size(size)
            .glass(CircleShape)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            painterResource(icon),
            contentDescription = description,
            tint = if (enabled) Ink else Ink.copy(alpha = 0.3f),
            modifier = Modifier.size(iconSize)
        )
    }
}

@Composable
fun GlassChip(text: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(50)
    Box(
        modifier = modifier
            .glass(shape, strength = if (selected) 1.4f else 0.8f)
            .then(if (selected) Modifier.border(1.5.dp, Ink, shape) else Modifier)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text,
            color = Ink,
            fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
        )
    }
}
