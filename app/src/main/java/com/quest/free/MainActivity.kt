package com.quest.free

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel

private val Bg = Color(0xFF0A0B10)
private val Card = Color(0xFF16181F)
private val Orange = Color(0xFFFFA11F)
private val Muted = Color(0xFF9AA0AE)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Orange, background = Bg, surface = Card)) {
                Surface(Modifier.fillMaxSize(), color = Bg) { QuestApp() }
            }
        }
    }
}

@Composable
fun QuestApp(vm: QuestViewModel = viewModel()) {
    BackHandler(enabled = vm.screen != Screen.HOME) { vm.back() }
    LocalView.current.keepScreenOn = vm.state is ExportState.Running
    Column(
        Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(20.dp)
    ) {
        Text(
            "Quest", color = Orange, fontSize = 26.sp, fontWeight = FontWeight.Bold,
            modifier = Modifier.align(Alignment.CenterHorizontally),
        )
        Spacer(Modifier.height(24.dp))
        when (vm.screen) {
            Screen.HOME -> Home(vm)
            else -> Work(vm)
        }
    }
}

@Composable
private fun ColumnScope.Home(vm: QuestViewModel) {
    Text("What do you want to do?", color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(16.dp))
    ModeCard("🎵", "Edit / Add Audio", "Cut, add audio, mute original…", true) { vm.open(Screen.AUDIO) }
    ModeCard("⚡", "Optimize now", "Fast · HDR & Dolby Vision preserved", false) { vm.open(Screen.OPTIMIZE) }
    ModeCard("🎬", "Optimize Anti-lag", "Smooth playback · slower · Dolby Vision removed", false) { vm.open(Screen.ANTILAG) }
    Spacer(Modifier.height(8.dp))
    Text(
        "Max 500 MB · HDR & Dolby Vision preserved", color = Muted, fontSize = 14.sp,
        modifier = Modifier.align(Alignment.CenterHorizontally),
    )
}

@Composable
private fun ModeCard(icon: String, title: String, subtitle: String, highlight: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 6.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(Card)
            .then(if (highlight) Modifier else Modifier)
            .clickable(onClick = onClick)
            .padding(18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(60.dp).clip(RoundedCornerShape(16.dp)).background(Color(0xFF22252E)),
            contentAlignment = Alignment.Center,
        ) { Text(icon, fontSize = 28.sp) }
        Spacer(Modifier.width(16.dp))
        Column {
            Text(title, color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            Text(subtitle, color = Muted, fontSize = 14.sp)
        }
    }
}

@Composable
private fun Work(vm: QuestViewModel) {
    val ctx = LocalContext.current
    val pickVideo = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { vm.videoUri = it }
    }
    val pickAudio = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { vm.audioUri = it }
    }
    val title = when (vm.screen) {
        Screen.OPTIMIZE -> "Optimize now"
        Screen.ANTILAG -> "Optimize Anti-lag"
        else -> "Edit / Add Audio"
    }
    Text(title, color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(16.dp))

    val running = vm.state is ExportState.Running

    OutlinedButton(
        onClick = { pickVideo.launch(arrayOf("video/*")) }, enabled = !running,
        modifier = Modifier.fillMaxWidth(), border = BorderStroke(1.dp, Orange),
    ) { Text(if (vm.videoUri == null) "Choose video" else "Video selected ✓ (tap to change)", color = Orange) }

    if (vm.screen == Screen.AUDIO) {
        Spacer(Modifier.height(10.dp))
        OutlinedButton(
            onClick = { pickAudio.launch(arrayOf("audio/*")) }, enabled = !running,
            modifier = Modifier.fillMaxWidth(), border = BorderStroke(1.dp, Orange),
        ) { Text(if (vm.audioUri == null) "Choose audio (optional)" else "Audio selected ✓ (tap to change)", color = Orange) }
        Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Mute original audio", color = Color.White, modifier = Modifier.weight(1f))
            Switch(checked = vm.muteOriginal, onCheckedChange = { vm.muteOriginal = it }, enabled = !running)
        }
        Text("The added audio is cut to the video length.", color = Muted, fontSize = 13.sp)
    }

    Spacer(Modifier.height(20.dp))
    Button(
        onClick = { vm.start() },
        enabled = vm.videoUri != null && !running && (vm.screen != Screen.AUDIO || vm.audioUri != null || vm.muteOriginal),
        colors = ButtonDefaults.buttonColors(containerColor = Orange, contentColor = Color.Black),
        modifier = Modifier.fillMaxWidth().height(52.dp),
    ) { Text("Export", fontWeight = FontWeight.Bold, fontSize = 17.sp) }

    Spacer(Modifier.height(20.dp))
    when (val s = vm.state) {
        ExportState.Idle -> {}
        is ExportState.Running -> {
            LinearProgressIndicator(progress = { s.progress }, modifier = Modifier.fillMaxWidth(), color = Orange)
            Spacer(Modifier.height(6.dp))
            Text("Exporting… ${(s.progress * 100).toInt()}%  (keep the app open)", color = Muted)
            TextButton(onClick = { vm.cancel() }) { Text("Cancel", color = Orange) }
        }
        is ExportState.Done -> {
            Text("Done ✓ Saved in Movies/Quest", color = Color(0xFF6BE675), fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = {
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = "video/mp4"
                        putExtra(Intent.EXTRA_STREAM, s.uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    ctx.startActivity(Intent.createChooser(send, "Share"))
                },
                colors = ButtonDefaults.buttonColors(containerColor = Card, contentColor = Color.White),
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Share (TikTok…)") }
        }
        is ExportState.Failed -> Text("Error: ${s.message}", color = Color(0xFFFF6B6B))
    }
}
