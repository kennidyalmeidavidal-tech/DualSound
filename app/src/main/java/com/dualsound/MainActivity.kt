package com.dualsound

import android.Manifest
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.delay

private val Bg = Color(0xFF0B0F1A); private val Panel = Color(0xFF141B2D); private val Blue = Color(0xFF2F80FF)
private val Dim = Color(0xFF8FA0BF); private val Good = Color(0xFF3DDC84); private val Warn = Color(0xFFFFB020); private val Bad = Color(0xFFFF5C5C)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = Blue, background = Bg, surface = Panel, onSurface = Color.White, onBackground = Color.White)) {
                Surface(Modifier.fillMaxSize(), color = Bg) { App() }
            }
        }
    }
}

@Composable
fun App(vm: AppVm = viewModel()) {
    var tab by remember { mutableIntStateOf(0) }
    val perms = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { vm.bt.start(); vm.runDiag() }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u -> u?.let { vm.load(it) } }
    LaunchedEffect(Unit) {
        val p = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 31) p += Manifest.permission.BLUETOOTH_CONNECT
        perms.launch(p.toTypedArray())
    }
    LaunchedEffect(Unit) { while (true) { vm.tick(); delay(200) } }
    val tabs = listOf("Início", "Calibrar", "Teste", "Rede", "Diagnóstico")
    Scaffold(containerColor = Bg, bottomBar = {
        NavigationBar(containerColor = Panel) {
            tabs.forEachIndexed { i, t ->
                NavigationBarItem(selected = tab == i, onClick = { tab = i }, icon = { Text(if (tab == i) "●" else "○") },
                    label = { Text(t, fontSize = 10.sp, maxLines = 1) })
            }
        }
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            when (tab) {
                0 -> Home(vm) { picker.launch(arrayOf("audio/*")) }
                1 -> Calib(vm)
                2 -> TestTab(vm)
                3 -> NetTab(vm)
                else -> DiagTab(vm)
            }
        }
    }
}

@Composable fun Card2(content: @Composable ColumnScope.() -> Unit) =
    Card(colors = CardDefaults.cardColors(containerColor = Panel), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp), content = content)
    }

@Composable fun Dot(c: Color) = Box(Modifier.size(10.dp).background(c, CircleShape))

@Composable fun Home(vm: AppVm, pick: () -> Unit) {
    Text("DUALSOUND", fontSize = 30.sp, fontWeight = FontWeight.Black, color = Blue, letterSpacing = 5.sp)
    Text("Bluetooth Sync", color = Dim)
    SpeakerCard(vm, 1); SpeakerCard(vm, 2)
    Card2 {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Dot(if (vm.syncWarn) Warn else if (vm.playing) Good else Dim); Text("Sincronização", fontWeight = FontWeight.Bold)
        }
        Text(vm.syncText, color = Dim, fontSize = 13.sp)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Switch(checked = vm.dualLocal, onCheckedChange = { vm.dualLocal = it }); Spacer(Modifier.width(8.dp))
            Text("Tentar 2 saídas Bluetooth neste celular", fontSize = 13.sp)
        }
    }
    OutlinedButton(onClick = { vm.bt.openSettings() }, Modifier.fillMaxWidth()) { Text("Conectar caixas (ajustes Bluetooth)") }
    OutlinedButton(onClick = pick, Modifier.fillMaxWidth()) { Text("Escolher música") }
    Card2 {
        Text(vm.trackName, fontWeight = FontWeight.Bold)
        Slider(value = vm.posMs.toFloat(), valueRange = 0f..maxOf(1f, vm.durMs.toFloat()),
            onValueChange = { vm.seeking = true; vm.posMs = it.toLong() }, onValueChangeFinished = { vm.seekTo(vm.posMs) })
        Text("%d:%02d / %d:%02d".format(vm.posMs / 60000, vm.posMs / 1000 % 60, vm.durMs / 60000, vm.durMs / 1000 % 60), color = Dim)
        Button(onClick = { if (vm.playing) vm.pause() else vm.play() }, Modifier.fillMaxWidth(), enabled = vm.durMs > 0 && !vm.loading) {
            Text(if (vm.playing) "Pausar" else "Iniciar reprodução")
        }
        Text("Volume geral"); Slider(vm.gain, { vm.gain = it })
        Text("Volume Caixa 1"); Slider(vm.vol1, { vm.vol1 = it })
        Text("Volume Caixa 2"); Slider(vm.vol2, { vm.vol2 = it })
        Text("Volume por caixa só tem efeito se o Android rotear cada AudioTrack para uma caixa diferente.", color = Dim, fontSize = 12.sp)
    }
}

@Composable fun SpeakerCard(vm: AppVm, n: Int) {
    val d = if (n == 1) vm.spk1 else vm.spk2
    var open by remember { mutableStateOf(false) }
    val conn = vm.bt.isConnected(d); val active = vm.bt.outputFor(d) != null
    Card2 {
        Text("Caixa $n", fontWeight = FontWeight.Bold)
        Box {
            OutlinedButton(onClick = { open = true }) { Text(d?.nm() ?: "Escolher caixa pareada") }
            DropdownMenu(open, { open = false }) {
                vm.bt.bonded.value.forEach { DropdownMenuItem(text = { Text(it.nm()) }, onClick = { vm.select(n, it); open = false }) }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Dot(if (d == null) Dim else if (conn) Good else Bad)
            Text(if (d == null) "Nenhuma selecionada" else if (conn) "Conectada" else "Desconectada (use Conectar caixas)")
        }
        if (d != null) Text("Saída de áudio ativa no Android: " + if (active) "sim" else "não", color = Dim, fontSize = 12.sp)
    }
}

@Composable fun Calib(vm: AppVm) {
    Text("Calibração", fontSize = 24.sp, fontWeight = FontWeight.Bold)
    Text("O app toca 8 cliques, grava com o microfone do celular e mede o atraso até chegar ao ar. " +
        "Faça uma caixa por vez: deixe SÓ a caixa a calibrar ativa no Android, coloque-a a ~30 cm do celular, " +
        "em ambiente silencioso. Repita na outra caixa na MESMA posição.", color = Dim, fontSize = 13.sp)
    for (n in 1..2) Card2 {
        val l = if (n == 1) vm.lat1 else vm.lat2
        Text("Caixa $n: " + (l?.let { "%.1f ms (referência)".format(it) } ?: "não calibrada"), fontWeight = FontWeight.Bold)
        Button(onClick = { vm.clickTest(n, n) }, enabled = !vm.busy) { Text("Calibrar Caixa $n") }
        val x = if (n == 1) vm.extra1 else vm.extra2
        Text("Atraso extra (ajuste fino): $x ms", fontSize = 13.sp)
        Slider(x.toFloat(), { if (n == 1) vm.extra1 = it.toInt() else vm.extra2 = it.toInt() }, valueRange = 0f..300f)
    }
    val a = vm.lat1; val b = vm.lat2
    if (a != null && b != null) Text("Diferença medida: %.1f ms → a caixa mais rápida será atrasada em %.0f ms.".format(a - b, kotlin.math.abs(a - b)), color = Dim)
    Text(vm.testText, color = Dim, fontSize = 13.sp)
}

@Composable fun TestTab(vm: AppVm) {
    Text("Teste de sincronização", fontSize = 24.sp, fontWeight = FontWeight.Bold)
    Text("Toca cliques e grava com o microfone. 'Ambas' mostra a separação entre as duas caixas (resolução ~3 ms). " +
        "'Só Caixa 1' e 'Só Caixa 2' medem cada uma separadamente: a diferença entre as duas é o erro de sincronia (com sinal). " +
        "Coloque o microfone à mesma distância das duas caixas.", color = Dim, fontSize = 13.sp)
    Button(onClick = { vm.clickTest(0) }, Modifier.fillMaxWidth(), enabled = !vm.busy) { Text("Teste: ambas juntas") }
    OutlinedButton(onClick = { vm.clickTest(1) }, Modifier.fillMaxWidth(), enabled = !vm.busy) { Text("Teste: só Caixa 1") }
    OutlinedButton(onClick = { vm.clickTest(2) }, Modifier.fillMaxWidth(), enabled = !vm.busy) { Text("Teste: só Caixa 2") }
    Card2 { Text(vm.testText.ifEmpty { "Sem resultado ainda." }, fontSize = 13.sp) }
}

@Composable fun NetTab(vm: AppVm) {
    var ip by remember { mutableStateOf("") }
    Text("Modo Rede (2 aparelhos)", fontSize = 24.sp, fontWeight = FontWeight.Bold)
    Text("Cada celular toca em UMA caixa e os dois seguem o mesmo relógio via Wi-Fi (mesma rede ou hotspot). " +
        "É o caminho tecnicamente viável quando o Android não aceita 2 saídas Bluetooth. " +
        "Carregue a MESMA música nos dois e calibre o atraso fino na aba Calibrar.", color = Dim, fontSize = 13.sp)
    Button(onClick = { vm.startMaster() }, Modifier.fillMaxWidth()) { Text("Este aparelho é o MESTRE") }
    OutlinedTextField(ip, { ip = it }, label = { Text("IP do mestre") }, singleLine = true, modifier = Modifier.fillMaxWidth())
    OutlinedButton(onClick = { vm.startFollower(ip) }, Modifier.fillMaxWidth(), enabled = ip.isNotBlank()) { Text("Este aparelho é o SEGUIDOR") }
    OutlinedButton(onClick = { vm.stopNet() }, Modifier.fillMaxWidth(), enabled = vm.netRole != 0) { Text("Desligar modo rede") }
    Card2 {
        Text(vm.netInfo.ifEmpty { "Modo rede desligado" }, fontWeight = FontWeight.Bold)
        vm.netLog.forEach { Text(it, color = Dim, fontSize = 12.sp) }
    }
}

@Composable fun DiagTab(vm: AppVm) {
    Text("Diagnóstico", fontSize = 24.sp, fontWeight = FontWeight.Bold)
    Button(onClick = { vm.runDiag() }, Modifier.fillMaxWidth()) { Text("Atualizar diagnóstico") }
    Card2 {
        vm.diag.forEach { r ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Dot(when (r.ok) { true -> Good; false -> Bad; null -> Dim })
                Text(r.label, fontSize = 13.sp, modifier = Modifier.weight(1f)); Text(r.value, color = Dim, fontSize = 13.sp, modifier = Modifier.weight(1f))
            }
        }
    }
    OutlinedButton(onClick = { vm.probe() }, Modifier.fillMaxWidth()) { Text("Sondar roteamento de 2 caixas (teste real)") }
    Text("Precisa de 2 caixas conectadas. O teste pede ao Android que cada AudioTrack vá para uma caixa e lê getRoutedDevice() para ver o que realmente aconteceu.", color = Dim, fontSize = 12.sp)
    if (vm.probeText.isNotEmpty()) Card2 { Text(vm.probeText, fontSize = 13.sp) }
}
