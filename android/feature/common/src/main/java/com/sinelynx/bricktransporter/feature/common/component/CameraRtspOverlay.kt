package com.sinelynx.bricktransporter.feature.common.component

import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView

/**
 * 摄像头 RTSP/HTTP-FLV 实时视频浮窗
 *
 * @param streamUrl 视频流地址
 * @param onClose 关闭浮窗回调，非空时显示右上角关闭按钮
 * @param modifier 布局 Modifier
 */
@Composable
fun CameraRtspOverlay(
    streamUrl: String?,
    onClose: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier
            .width(326.dp)
            .height(233.dp),
        shape = RoundedCornerShape(16.dp),
        color = Color.Black,
        shadowElevation = 8.dp,
        border = BorderStroke(4.dp, Color.White)
    ) {
        Box(Modifier.fillMaxSize()) {
            RtspVideoView(
                streamUrl = streamUrl,
                modifier = Modifier.fillMaxSize()
            )
            // 实时视角标签
            Row(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(start = 14.dp, top = 13.dp)
                    .height(24.dp)
                    .widthIn(min = 80.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(Color(0xFFD82B2A))
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(Color.White)
                )
                Text(
                    text = "实时视角",
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium
                )
            }

            // 关闭按钮
            if (onClose != null) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(8.dp)
                        .size(24.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.5f))
                        .clickable(onClick = onClose),
                    contentAlignment = Alignment.Center
                ) {
                    Text(text = "×", color = Color.White, fontSize = 16.sp)
                }
            }
        }
    }
}

/**
 * 低延迟 RTSP/HTTP-FLV 视频播放控件
 *
 * 配置极限低延迟 [DefaultLoadControl]，并采用主线程 Handler 异步 Safe Release 模式，
 * 避免在 Compose 组件销毁时阻塞主线程渲染帧。
 */
@Composable
fun RtspVideoView(
    streamUrl: String?,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val player = remember {
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                200, // minBufferMs: 最小缓冲 200ms
                500, // maxBufferMs: 最大缓冲 500ms
                100, // bufferForPlaybackMs: 起播缓冲 100ms
                200  // bufferForPlaybackAfterRebufferMs: 卡顿恢复缓冲 200ms
            )
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

        ExoPlayer.Builder(context)
            .setLoadControl(loadControl)
            .build().apply {
                repeatMode = Player.REPEAT_MODE_OFF
            }
    }
    val playerView = remember {
        PlayerView(context).apply {
            useController = false
            setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
        }
    }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }

    DisposableEffect(player, playerView, mainHandler) {
        onDispose {
            // 先断开视图连结，避免 Surface 绑定解码器
            playerView.player = null
            // 异步释放播放器资源，防止 Compose 销毁阶段同步卡死主线程
            val p = player
            mainHandler.post {
                runCatching {
                    p.stop()
                    p.clearMediaItems()
                    p.release()
                }
            }
        }
    }

    LaunchedEffect(streamUrl) {
        playerView.player = player
        player.stop()
        player.clearMediaItems()
        if (!streamUrl.isNullOrBlank()) {
            player.setMediaItem(MediaItem.fromUri(streamUrl))
            player.prepare()
            player.playWhenReady = true
        } else {
            player.playWhenReady = false
        }
    }

    AndroidView(
        factory = { playerView },
        modifier = modifier,
        update = { it.player = player }
    )
}
