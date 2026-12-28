package you.mobius.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** The size the framed screen is laid out at, a common phone size, before it's scaled into the frame. */
private val ScreenWidth = 390.dp
private val ScreenHeight = 844.dp

private val Background = Brush.verticalGradient(listOf(Color(0xFF2A1F5C), Color.Black))
private val BezelColor = Color(0xFF2A2A2A)

/** Brushed silver, lit from the top left. */
private val Aluminum = Brush.linearGradient(
    0f to Color(0xFFF7F7F9),
    0.18f to Color(0xFFB4B6BD),
    0.38f to Color(0xFFE6E7EB),
    0.62f to Color(0xFF9A9CA4),
    0.82f to Color(0xFFD9DADF),
    1f to Color(0xFF85878F),
)
private val AluminumEdge = Color(0xFF6E7078)
private val MetalWidth = 5.dp
private val GlassWidth = 5.dp
private val ScreenCorner = 38.dp

/**
 * A store screenshot: [caption] and [subcaption] at the top and [screen] in a phone below them, which
 * runs off the bottom edge when the frame is too short for all of it. [aluminum] draws the phone with
 * a metal frame, side buttons and a camera cutout instead of a plain dark border.
 */
@Composable
internal fun StoreFrame(
    caption: String,
    subcaption: String,
    aluminum: Boolean = false,
    screen: @Composable () -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize().clipToBounds().background(Background)) {
        val deviceWidth = maxWidth * 0.78f
        val scale = deviceWidth / ScreenWidth
        val frameHeight = maxHeight
        Column(
            modifier = Modifier.fillMaxSize().padding(top = frameHeight * 0.06f),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = caption,
                color = Color.White,
                fontSize = 30.sp,
                lineHeight = 34.sp,
                fontWeight = FontWeight.ExtraBold,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 24.dp),
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = subcaption,
                color = Lavender,
                fontSize = 17.sp,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 24.dp),
            )
            Spacer(Modifier.height(frameHeight * 0.04f))
            if (aluminum) {
                AluminumPhone(deviceWidth, ScreenHeight * scale, scale, screen)
            } else {
                Phone(deviceWidth, ScreenHeight * scale, scale, screen)
            }
        }
    }
}

@Composable
private fun Phone(width: Dp, height: Dp, scale: Float, screen: @Composable () -> Unit) {
    val shape = RoundedCornerShape(36.dp)
    Box(
        modifier = Modifier
            // Keeps its full height when the frame is shorter; the frame cuts off the bottom.
            .wrapContentHeight(Alignment.Top, unbounded = true)
            .size(width, height)
            .clip(shape)
            .background(Color.Black)
            .border(6.dp, BezelColor, shape),
        contentAlignment = Alignment.Center,
    ) {
        ScaledScreen(scale, statusBar = 24.dp, screen)
    }
}

/** [screen] laid out at full phone size, then drawn smaller, so it looks like it does on a phone. */
@Composable
private fun ScaledScreen(scale: Float, statusBar: Dp, screen: @Composable () -> Unit) {
    Box(
        Modifier
            .requiredSize(ScreenWidth, ScreenHeight)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .padding(top = statusBar),
    ) {
        screen()
    }
}

/** A [width]×[height] screen in an aluminum frame, which goes around it. */
@Composable
private fun AluminumPhone(width: Dp, height: Dp, scale: Float, screen: @Composable () -> Unit) {
    val rim = MetalWidth + GlassWidth
    val metalShape = RoundedCornerShape(ScreenCorner + rim)
    val glassShape = RoundedCornerShape(ScreenCorner + GlassWidth)
    Box(Modifier.wrapContentHeight(Alignment.Top, unbounded = true).size(width + rim * 2, height + rim * 2)) {
        // Action and volume buttons, then the side button, half hidden behind the frame.
        SideButton(Alignment.TopStart, top = 112.dp, height = 24.dp)
        SideButton(Alignment.TopStart, top = 158.dp, height = 46.dp)
        SideButton(Alignment.TopStart, top = 216.dp, height = 46.dp)
        SideButton(Alignment.TopEnd, top = 176.dp, height = 74.dp)
        Box(
            Modifier
                .fillMaxSize()
                .clip(metalShape)
                .background(Aluminum)
                .border(0.7.dp, AluminumEdge, metalShape)
                .padding(MetalWidth)
                .clip(glassShape)
                .background(Color.Black)
                .border(0.7.dp, AluminumEdge, glassShape)
                .padding(GlassWidth)
                .clip(RoundedCornerShape(ScreenCorner)),
            contentAlignment = Alignment.Center,
        ) {
            ScaledScreen(scale, statusBar = 59.dp, screen)
            Box(
                Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 11.dp * scale)
                    .size(122.dp * scale, 36.dp * scale)
                    .clip(RoundedCornerShape(50))
                    .background(Color(0xFF151517)),
            )
        }
    }
}

@Composable
private fun BoxScope.SideButton(side: Alignment, top: Dp, height: Dp) {
    val out = if (side == Alignment.TopStart) (-2.5).dp else 2.5.dp
    Box(
        Modifier
            .align(side)
            .offset(x = out, y = top)
            .size(6.dp, height)
            .clip(RoundedCornerShape(2.dp))
            .background(Color(0xFFA6A8B0)),
    )
}

/** Play's feature graphic, 1024×500: the name and what the app is, on the same background. */
@Composable
internal fun FeatureGraphic() {
    Column(
        modifier = Modifier.fillMaxSize().background(Background).padding(horizontal = 40.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Text("Möbius", color = Color.White, fontSize = 56.sp, fontWeight = FontWeight.ExtraBold)
        Spacer(Modifier.height(8.dp))
        Text(
            text = "Your apps and AI agents.\nOne workspace.",
            color = Lavender,
            fontSize = 24.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
