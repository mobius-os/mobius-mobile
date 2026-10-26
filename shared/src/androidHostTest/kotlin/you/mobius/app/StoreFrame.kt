package you.mobius.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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

/**
 * A store screenshot: [caption] and [subcaption] at the top and [screen] in a phone below them, which
 * runs off the bottom edge when the frame is too short for all of it.
 */
@Composable
internal fun StoreFrame(caption: String, subcaption: String, screen: @Composable () -> Unit) {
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
            Phone(deviceWidth, ScreenHeight * scale, scale, screen)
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
        // Laid out at full phone size, then drawn smaller, so the screen looks like it does on a phone.
        Box(
            Modifier
                .requiredSize(ScreenWidth, ScreenHeight)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                }
                .padding(top = 24.dp),
        ) {
            screen()
        }
    }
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
