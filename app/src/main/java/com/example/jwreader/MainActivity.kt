package com.example.jwreader

import android.annotation.SuppressLint
import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class ReaderVM(app: Application) : AndroidViewModel(app) {
    var pub by mutableStateOf<Pub?>(null); private set
    var html by mutableStateOf<String?>(null); private set
    var docTitle by mutableStateOf(""); private set
    var loading by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null); private set

    fun open(uri: Uri) { viewModelScope.launch {
        loading = true; error = null; html = null; pub = null
        try { pub = withContext(Dispatchers.IO) { Pub.open(getApplication(), uri) } }
        catch (e: Exception) { error = e.message ?: "Couldn't open this file" }
        loading = false
    } }
    fun read(d: DocItem) { viewModelScope.launch {
        try { html = withContext(Dispatchers.IO) { pub!!.html(d.id) }; docTitle = d.title }
        catch (e: Exception) { error = "Couldn't read this document" }
    } }
    fun closeDoc() { html = null }
    fun closePub() { html = null; pub = null }
}

class MainActivity : ComponentActivity() {
    private val vm: ReaderVM by viewModels()
    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        enableEdgeToEdge()
        if (s == null) intent?.data?.let(vm::open)
        setContent { Theme { App(vm) } }
    }
    override fun onNewIntent(i: Intent) { super.onNewIntent(i); i.data?.let(vm::open) }
}

@Composable fun Theme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme(); val ctx = LocalContext.current
    val scheme = if (Build.VERSION.SDK_INT >= 31) { if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx) }
                 else if (dark) darkColorScheme() else lightColorScheme()
    MaterialTheme(colorScheme = scheme, content = content)
}

/** "Liquid glass" look without costly blur: translucent fill + bright rim light. Cheap on 4 GB RAM. */
@Composable private fun GlassBox(modifier: Modifier = Modifier, onClick: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(26.dp)
    val tint = MaterialTheme.colorScheme.surface
    Surface(
        modifier = modifier, shape = shape, color = Color.Transparent,
        border = BorderStroke(1.dp, Brush.linearGradient(listOf(Color.White.copy(.75f), Color.White.copy(.08f), Color.White.copy(.35f))))
    ) {
        Column(
            Modifier.then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
                .background(Brush.verticalGradient(listOf(tint.copy(.62f), tint.copy(.28f))))
                .padding(horizontal = 20.dp, vertical = 16.dp), content = content
        )
    }
}

@Composable fun App(vm: ReaderVM) {
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(vm::open) }
    val c = MaterialTheme.colorScheme
    BackHandler(vm.html != null || vm.pub != null) { if (vm.html != null) vm.closeDoc() else vm.closePub() }
    Box(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(c.primaryContainer, c.surface, c.tertiaryContainer)))) {
        when {
            vm.html != null -> Reader(vm)
            vm.pub != null -> Contents(vm)
            else -> Home(vm) { picker.launch(arrayOf("*/*")) }
        }
    }
}

@Composable fun Home(vm: ReaderVM, pick: () -> Unit) {
    Column(Modifier.fillMaxSize().systemBarsPadding().padding(24.dp), Arrangement.Center, Alignment.CenterHorizontally) {
        GlassBox(Modifier.fillMaxWidth()) {
            Text("JW Reader", style = MaterialTheme.typography.displaySmall, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
            Spacer(Modifier.height(8.dp))
            Text("Open a .jwpub publication and read it offline.", modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
            Spacer(Modifier.height(20.dp))
            if (vm.loading) CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally))
            else Button(pick, Modifier.fillMaxWidth()) { Text("Open .jwpub file") }
            vm.error?.let { Spacer(Modifier.height(12.dp)); Text(it, color = MaterialTheme.colorScheme.error) }
        }
    }
}

@Composable fun Contents(vm: ReaderVM) {
    val p = vm.pub ?: return
    Column(Modifier.fillMaxSize().systemBarsPadding().padding(horizontal = 16.dp)) {
        GlassBox(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(vm::closePub) { Text("‹ Close") }
                Text(p.title, style = MaterialTheme.typography.titleMedium, maxLines = 2)
            }
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 16.dp)) {
            items(p.docs, key = { it.id }) { d ->
                GlassBox(Modifier.fillMaxWidth(), onClick = { vm.read(d) }) { Text(d.title, style = MaterialTheme.typography.bodyLarge) }
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable fun Reader(vm: ReaderVM) {
    val body = vm.html ?: return
    val c = MaterialTheme.colorScheme
    val fg = String.format("#%06X", 0xFFFFFF and c.onSurface.toArgb())
    val page = """<html><head><meta name="viewport" content="width=device-width,initial-scale=1"><style>
        body{font-family:sans-serif;line-height:1.65;padding:8px 16px 48px;color:$fg;background:transparent;font-size:17px}
        img{max-width:100%;height:auto;border-radius:12px}a{color:inherit}</style></head><body>$body</body></html>"""
    val base = "file://${vm.pub?.dir?.path}/"
    Column(Modifier.fillMaxSize().systemBarsPadding()) {
        GlassBox(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(vm::closeDoc) { Text("‹ Back") }
                Text(vm.docTitle, style = MaterialTheme.typography.titleMedium, maxLines = 1)
            }
        }
        AndroidView(modifier = Modifier.fillMaxSize(), factory = { ctx ->
            WebView(ctx).apply {
                setBackgroundColor(android.graphics.Color.TRANSPARENT)
                settings.javaScriptEnabled = false
                settings.allowFileAccess = true
            }
        }, update = { it.loadDataWithBaseURL(base, page, "text/html", "utf-8", null) },
           onRelease = { it.destroy() })
    }
}
