package com.aracayansit.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Phone
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.aracayansit.AppCatalog
import com.aracayansit.AynaEngine

/** Ekranın anlık durumu (etkinlik, değişikliklerde yeniden oluşturur). */
data class UiState(
    val carConnected: Boolean = false,
    val projecting: Boolean = false,
    val mode: AynaEngine.Mode = AynaEngine.Mode.HOME,
    val stageApp: String? = null,
    val shizukuRunning: Boolean = false,
    val shizukuPermission: Boolean = false,
    val shizukuConnected: Boolean = false,
    val overlayPermission: Boolean = false,
    val dimmed: Boolean = false,
    val phoneScreenOff: Boolean = false,
    val favorites: List<AppCatalog.AppEntry> = emptyList(),
    val autoScreenOff: Boolean = true,
    val keepRunningLocked: Boolean = true,
    val forceLandscape: Boolean = false,
    val versionCode: Int = 0,
    val updateStatus: String = "",
    val updateButton: String = "GÜNCELLEMELERİ DENETLE",
    val updateBusy: Boolean = false,
)

/** Ekrandaki düğmelerin yaptığı işler. */
interface AynaActions {
    fun toggleShare()
    fun openApp(packageName: String)
    fun toggleFavorite(packageName: String)
    fun moveFavorite(packageName: String, delta: Int)
    fun resetFavorites()
    fun installedApps(): List<AppCatalog.AppEntry>
    fun shizukuAction()
    fun requestOverlayPermission()
    fun setAutoScreenOff(v: Boolean)
    fun setKeepRunningLocked(v: Boolean)
    fun setForceLandscape(v: Boolean)
    fun togglePhoneScreen()
    fun toggleDim()
    fun updateAction()
    fun logLines(): List<String>
    fun copyLog()
}

@Composable
fun AynaScreen(state: UiState, actions: AynaActions) {
    var showPicker by remember { mutableStateOf(false) }

    Box(Modifier.fillMaxSize().background(AynaColors.background)) {
        // Arka plandaki yumuşak ışıklar
        Box(
            Modifier
                .size(420.dp)
                .background(Brush.radialGradient(listOf(AynaColors.Violet.copy(alpha = 0.28f), Color.Transparent)))
        )
        Column(
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Header(state)
            StatusRow(state)
            ShareCard(state, actions)
            AppsCard(state, actions, onAdd = { showPicker = true })
            PhoneScreenCard(state, actions)
            AdvancedCard(state, actions)
            PermissionsCard(state, actions)
            UpdateCard(state, actions)
            InfoCard()
            DiagnosticsCard(actions)
            Text(
                "Ayna  •  Sürüm ${state.versionCode}",
                style = MaterialTheme.typography.bodySmall,
                color = AynaColors.TextMuted,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)
            )
        }
    }

    if (showPicker) {
        AppPickerDialog(state, actions, onDismiss = { showPicker = false })
    }
}

@Composable
private fun Header(state: UiState) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
        AynaLogo(60.dp)
        Spacer(Modifier.width(16.dp))
        Column {
            Text("Ayna", style = MaterialTheme.typography.displaySmall)
            Text(
                if (state.carConnected) "Araç ekranı bağlı" else "Telefonunuz, aracınızın ekranında",
                style = MaterialTheme.typography.bodyMedium,
                color = AynaColors.TextMuted
            )
        }
    }
}

@Composable
private fun StatusRow(state: UiState) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        StatusChip(
            "Araç", if (state.carConnected) "Bağlı" else "Bekleniyor",
            if (state.carConnected) AynaColors.Green else AynaColors.Amber,
            Modifier.weight(1f)
        )
        StatusChip(
            "Mod", if (state.shizukuConnected) "Gelişmiş" else "Standart",
            if (state.shizukuConnected) AynaColors.Violet else AynaColors.TextMuted,
            Modifier.weight(1f)
        )
        StatusChip(
            "Paylaşım", if (state.projecting) "Açık" else "Kapalı",
            if (state.projecting) AynaColors.Green else AynaColors.TextMuted,
            Modifier.weight(1f)
        )
    }
}

@Composable
private fun ShareCard(state: UiState, actions: AynaActions) {
    GlassCard(highlight = state.projecting) {
        SectionTitle("Ekran paylaşımı", Icons.Rounded.Phone)
        Text(
            if (state.projecting) "Telefonunuzun ekranı araç ekranına yansıtılıyor. Araçtaki \"Telefon\" düğmesiyle görüntüye geçebilirsiniz."
            else "Telefon ekranınızı olduğu gibi araç ekranına yansıtır. Uygulamaları gelişmiş mod olmadan açmak için de gereklidir.",
            style = MaterialTheme.typography.bodyMedium,
            color = AynaColors.TextMuted
        )
        Spacer(Modifier.height(16.dp))
        GradientButton(
            text = if (state.projecting) "Paylaşımı durdur" else "Ekranı paylaş",
            onClick = actions::toggleShare,
            icon = if (state.projecting) Icons.Rounded.Close else Icons.Rounded.PlayArrow,
            filled = !state.projecting
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AppsCard(state: UiState, actions: AynaActions, onAdd: () -> Unit) {
    GlassCard {
        SectionTitle("Uygulamalarım", Icons.Rounded.Star) {
            Text(
                "Düzenle",
                style = MaterialTheme.typography.labelLarge,
                color = AynaColors.Lavender,
                modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClick = onAdd).padding(6.dp)
            )
        }
        Text(
            if (state.shizukuConnected) "Dokunduğunuz uygulama doğrudan araç ekranında açılır."
            else "Dokunduğunuz uygulama telefonda açılır ve araç ekranına yansıtılır (ekran paylaşımı açık olmalı).",
            style = MaterialTheme.typography.bodySmall,
            color = AynaColors.TextMuted
        )
        Spacer(Modifier.height(14.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            state.favorites.forEach { app ->
                FavoriteTile(app, running = state.stageApp == app.packageName, actions = actions)
            }
            AddTile(onAdd)
        }
        Spacer(Modifier.height(6.dp))
        Text(
            "Basılı tutarak sırasını değiştirebilir ya da listeden çıkarabilirsiniz.",
            style = MaterialTheme.typography.bodySmall,
            color = AynaColors.TextMuted.copy(alpha = 0.7f)
        )
    }
}

@Composable
private fun rememberIcon(packageName: String): ImageBitmap? =
    remember(packageName) { AppCatalog.icon(packageName, 144)?.asImageBitmap() }

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FavoriteTile(app: AppCatalog.AppEntry, running: Boolean, actions: AynaActions) {
    var menu by remember { mutableStateOf(false) }
    val icon = rememberIcon(app.packageName)
    Box {
        Column(
            Modifier
                .width(72.dp)
                .clip(RoundedCornerShape(16.dp))
                .combinedClickable(
                    onClick = { actions.openApp(app.packageName) },
                    onLongClick = { menu = true }
                )
                .padding(vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                Modifier
                    .size(56.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .then(if (running) Modifier.border(2.dp, AynaColors.accent, RoundedCornerShape(16.dp)) else Modifier),
                contentAlignment = Alignment.Center
            ) {
                if (icon != null) Image(icon, app.label, Modifier.size(52.dp))
                else Box(Modifier.size(52.dp).background(Color(0x22FFFFFF)))
            }
            Spacer(Modifier.height(6.dp))
            Text(
                app.label,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center
            )
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text("Aç") }, onClick = { menu = false; actions.openApp(app.packageName) })
            DropdownMenuItem(text = { Text("Sola taşı") }, onClick = { menu = false; actions.moveFavorite(app.packageName, -1) })
            DropdownMenuItem(text = { Text("Sağa taşı") }, onClick = { menu = false; actions.moveFavorite(app.packageName, 1) })
            DropdownMenuItem(text = { Text("Listeden çıkar") }, onClick = { menu = false; actions.toggleFavorite(app.packageName) })
        }
    }
}

@Composable
private fun AddTile(onAdd: () -> Unit) {
    Column(
        Modifier
            .width(72.dp)
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onAdd)
            .padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            Modifier
                .size(56.dp)
                .clip(RoundedCornerShape(16.dp))
                .border(1.2.dp, AynaColors.accent, RoundedCornerShape(16.dp))
                .background(Color(0x0DFFFFFF)),
            contentAlignment = Alignment.Center
        ) {
            Icon(Icons.Rounded.Add, null, tint = AynaColors.Lavender, modifier = Modifier.size(26.dp))
        }
        Spacer(Modifier.height(6.dp))
        Text("Ekle", style = MaterialTheme.typography.labelMedium, color = AynaColors.Lavender)
    }
}

@Composable
private fun PhoneScreenCard(state: UiState, actions: AynaActions) {
    GlassCard {
        SectionTitle("Telefon ekranı ve pil", Icons.Rounded.Lock)
        SettingSwitch(
            "Telefon kilitlenince araçta devam et",
            "Telefonunuzu her zamanki gibi açıp kapatın, mesajlarınıza bakın. Güç tuşuyla kilitlediğinizde araçtaki uygulama oynamaya devam eder. Gelişmiş mod gerekir.",
            state.keepRunningLocked && state.shizukuConnected,
            actions::setKeepRunningLocked,
            enabled = state.shizukuConnected
        )
        SettingSwitch(
            "Araçtan uygulama açınca telefonu kilitle",
            "Pil tasarrufu: araç ekranından bir uygulama açtığınızda telefon kendiliğinden kilitlenir, araçta görüntü sürer. Gelişmiş mod gerekir.",
            state.autoScreenOff && state.shizukuConnected,
            actions::setAutoScreenOff,
            enabled = state.shizukuConnected
        )
        SettingSwitch(
            "Telefon ekranını gösterirken yataya çevir",
            "Araçta \"Telefon Ekranı\" açıkken telefon yatay döner, görüntü araç ekranını doldurur. Kapalıyken telefon hiç dönmez.",
            state.forceLandscape,
            actions::setForceLandscape,
            enabled = state.overlayPermission
        )
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SoftButton(
                if (state.phoneScreenOff) "Telefon ekranını aç" else "Telefon ekranını kapat",
                actions::togglePhoneScreen,
                Modifier.weight(1f),
                enabled = state.shizukuConnected && (state.projecting || state.mode == AynaEngine.Mode.STAGE || state.phoneScreenOff)
            )
            SoftButton(
                if (state.dimmed) "Aydınlat" else "Karart",
                actions::toggleDim,
                Modifier.weight(1f),
                enabled = state.overlayPermission && state.projecting
            )
        }
    }
}

@Composable
private fun AdvancedCard(state: UiState, actions: AynaActions) {
    GlassCard(highlight = state.shizukuConnected) {
        SectionTitle("Gelişmiş mod", Icons.Rounded.Build) {
            if (state.shizukuConnected) Icon(Icons.Rounded.CheckCircle, null, tint = AynaColors.Green)
        }
        Text(
            when {
                state.shizukuConnected -> "Açık. Uygulamalar doğrudan araç ekranında, telefondan bağımsız açılır."
                !state.shizukuRunning -> "Kapalı. Shizuku uygulaması çalışmıyor."
                !state.shizukuPermission -> "Shizuku çalışıyor, Ayna'ya izin verilmesi gerekiyor."
                else -> "Shizuku'ya bağlanılıyor…"
            },
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium
        )
        Spacer(Modifier.height(8.dp))
        Bullet("Uygulamalar araç ekranında yatay ve tam boy açılır, telefonda başka iş yapabilirsiniz.")
        Bullet("Araç ekranına dokunarak uygulamaları kullanırsınız; \"Geri\" düğmesi çalışır.")
        Bullet("Telefon kilitliyken ve ekranı kapalıyken araçta oynatma sürer.")
        if (!state.shizukuConnected) {
            Spacer(Modifier.height(14.dp))
            GradientButton(
                text = when {
                    !state.shizukuRunning -> "Shizuku'yu aç"
                    !state.shizukuPermission -> "Shizuku iznini ver"
                    else -> "Yeniden bağlan"
                },
                onClick = actions::shizukuAction,
                icon = Icons.Rounded.Settings,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                "Telefon yeniden başlayınca Shizuku durur: Geliştirici seçeneklerinden Kablosuz hata ayıklamayı açıp Shizuku'da Başlat'a basın.",
                style = MaterialTheme.typography.bodySmall,
                color = AynaColors.TextMuted
            )
        }
    }
}

@Composable
private fun PermissionsCard(state: UiState, actions: AynaActions) {
    GlassCard {
        SectionTitle("İzinler", Icons.Rounded.CheckCircle)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Diğer uygulamaların üzerinde göster", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                Text(
                    "Karartma, yatay mod ve araçtan telefonda uygulama açmak için.",
                    style = MaterialTheme.typography.bodySmall,
                    color = AynaColors.TextMuted
                )
            }
            Spacer(Modifier.width(12.dp))
            if (state.overlayPermission) {
                Icon(Icons.Rounded.CheckCircle, null, tint = AynaColors.Green)
            } else {
                SoftButton("İzin ver", actions::requestOverlayPermission)
            }
        }
        Spacer(Modifier.height(16.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Shizuku (gelişmiş mod)", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                Text(
                    when {
                        state.shizukuConnected -> "Bağlı. Uygulamalar doğrudan araç ekranında açılır."
                        !state.shizukuRunning -> "Shizuku çalışmıyor. Shizuku uygulamasında Başlat'a basın."
                        !state.shizukuPermission -> "Shizuku çalışıyor; Ayna'ya izin verin."
                        else -> "Bağlanıyor…"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = AynaColors.TextMuted
                )
            }
            Spacer(Modifier.width(12.dp))
            if (state.shizukuConnected) {
                Icon(Icons.Rounded.CheckCircle, null, tint = AynaColors.Green)
            } else {
                SoftButton(
                    when {
                        !state.shizukuRunning -> "Aç"
                        !state.shizukuPermission -> "İzin ver"
                        else -> "Bağlan"
                    },
                    actions::shizukuAction
                )
            }
        }
    }
}

@Composable
private fun UpdateCard(state: UiState, actions: AynaActions) {
    GlassCard {
        SectionTitle("Güncelleme", Icons.Rounded.Refresh)
        Text(
            state.updateStatus.ifBlank { "Sürüm ${state.versionCode}" },
            style = MaterialTheme.typography.bodyMedium,
            color = AynaColors.TextMuted
        )
        Spacer(Modifier.height(12.dp))
        SoftButton(state.updateButton, actions::updateAction, Modifier.fillMaxWidth(), enabled = !state.updateBusy)
    }
}

@Composable
private fun DiagnosticsCard(actions: AynaActions) {
    var open by remember { mutableStateOf(false) }
    GlassCard {
        SectionTitle("Tanılama", Icons.Rounded.Settings) {
            Text(
                if (open) "Gizle" else "Göster",
                style = MaterialTheme.typography.labelLarge,
                color = AynaColors.Lavender,
                modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { open = !open }.padding(6.dp)
            )
        }
        Text(
            "Bir sorun olursa bu günlüğü kopyalayıp gönderin; ne olduğunu hemen görebilirim.",
            style = MaterialTheme.typography.bodySmall,
            color = AynaColors.TextMuted
        )
        if (open) {
            Spacer(Modifier.height(10.dp))
            val lines = remember(open) { actions.logLines().takeLast(60).reversed() }
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0x22000000))
                    .padding(10.dp)
            ) {
                if (lines.isEmpty()) Text("Henüz kayıt yok.", style = MaterialTheme.typography.bodySmall, color = AynaColors.TextMuted)
                lines.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = AynaColors.TextMuted) }
            }
            Spacer(Modifier.height(10.dp))
            SoftButton("Günlüğü kopyala", actions::copyLog, Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun InfoCard() {
    GlassCard {
        SectionTitle("Bilmeniz gerekenler", Icons.Rounded.Info)
        Bullet("Netflix, Disney+, HBO Max, beIN, Exxen, BluTV, Gain ve Tabii gibi uygulamalar içeriklerini kopya korumasıyla oynatır. Bu uygulamalarda video araç ekranında siyah görünebilir; bu sistemin bir kuralıdır. YouTube, Spotify ve IPTV oynatıcılar sorunsuz çalışır.")
        Bullet("Güvenliğiniz için videoları yalnızca araç park hâlindeyken izleyin.", AynaColors.Amber)
        Bullet("Ses, Android Auto üzerinden aracın hoparlörlerinden gelir. Instagram, telefon sessiz ya da titreşim modundayken videoları sessiz başlatır: telefonu sesli moda alın ya da videodaki hoparlör simgesine dokunun.")
        Bullet("Harita: araçta Menü → Harita. Pencerenin içindeki + / − haritayı yakınlaştırır. Sağ alttaki düğmelerle pencereyi büyütün, küçültün ya da köşeye taşıyın. Tekrar Harita'ya basınca gizlenir.")
        Bullet("Telefondan Google Haritalar'ı açarsanız harita telefona geçer; telefonu kilitleyince ya da araçtaki pencereye dokununca geri gelir.")
        Bullet("Araç ekranında sağ alttaki kaydırma (✥) düğmesine basınca sürükleyerek kaydırabilirsiniz.")
    }
}

// ----------------------------------------------------------------------
// Uygulama seçici
// ----------------------------------------------------------------------

@Composable
private fun AppPickerDialog(state: UiState, actions: AynaActions, onDismiss: () -> Unit) {
    var query by remember { mutableStateOf("") }
    val all = remember { actions.installedApps() }
    val favorites = state.favorites.map { it.packageName }.toSet()
    val filtered = if (query.isBlank()) all else all.filter { it.label.contains(query, ignoreCase = true) }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Column(
            Modifier
                .fillMaxSize()
                .background(AynaColors.background)
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(20.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Uygulama seç", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                Text(
                    "Varsayılana dön",
                    style = MaterialTheme.typography.labelLarge,
                    color = AynaColors.Lavender,
                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { actions.resetFavorites() }.padding(6.dp)
                )
                Spacer(Modifier.width(4.dp))
                Box(
                    Modifier.size(40.dp).clip(CircleShape).background(Color(0x14FFFFFF)).clickable(onClick = onDismiss),
                    contentAlignment = Alignment.Center
                ) { Icon(Icons.Rounded.Close, "Kapat", tint = AynaColors.Text) }
            }
            Spacer(Modifier.height(14.dp))
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                leadingIcon = { Icon(Icons.Rounded.Search, null) },
                placeholder = { Text("Ara") },
                singleLine = true,
                shape = RoundedCornerShape(16.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = AynaColors.Violet,
                    unfocusedBorderColor = AynaColors.Outline,
                    cursorColor = AynaColors.Cyan,
                ),
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(10.dp))
            Text(
                "Seçtiğiniz uygulamalar araç ekranında ve burada \"Uygulamalarım\"da görünür.",
                style = MaterialTheme.typography.bodySmall,
                color = AynaColors.TextMuted
            )
            Spacer(Modifier.height(8.dp))
            LazyColumn(Modifier.fillMaxWidth().weight(1f)) {
                items(filtered, key = { it.packageName }) { app ->
                    val selected = app.packageName in favorites
                    val icon = rememberIcon(app.packageName)
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .clickable { actions.toggleFavorite(app.packageName) }
                            .padding(horizontal = 8.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (icon != null) Image(icon, null, Modifier.size(40.dp))
                        else Box(Modifier.size(40.dp).clip(RoundedCornerShape(10.dp)).background(Color(0x22FFFFFF)))
                        Spacer(Modifier.width(14.dp))
                        Text(app.label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                        Box(
                            Modifier
                                .size(26.dp)
                                .clip(CircleShape)
                                .then(
                                    if (selected) Modifier.background(AynaColors.accent)
                                    else Modifier.border(1.5.dp, AynaColors.Outline, CircleShape)
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            if (selected) Icon(Icons.Rounded.CheckCircle, null, tint = Color.White, modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
        }
    }
}
