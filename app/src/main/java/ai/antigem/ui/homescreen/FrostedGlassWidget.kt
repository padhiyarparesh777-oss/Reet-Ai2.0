package ai.antigem.ui.homescreen

import android.content.Context
import android.content.res.Configuration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.datastore.preferences.core.Preferences
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.LocalState
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.ContentScale
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import ai.antigem.R
import ai.antigem.data.homescreen.HomeChat
import ai.antigem.data.homescreen.HomeData
import ai.antigem.data.homescreen.HomeLinks
import ai.antigem.data.homescreen.HomePrefs
import ai.antigem.data.homescreen.HomeSnapshot
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Adjustable Frosted Glass Hub widget: adapts smoothly across any launcher size from 1x1 up to 5x5
 * with a layered translucent frosted glass aesthetic, Live Call hero action, quick tools, and recent chats.
 */
class FrostedGlassWidget : GlanceAppWidget() {
    override val sizeMode: SizeMode = SizeMode.Exact

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        HomeSnapshot.load(context)
        provideContent { HomeWidgetTheme { FrostedGlassContent(preview = false) } }
    }

    override suspend fun providePreview(context: Context, widgetCategory: Int) {
        HomeSnapshot.load(context)
        provideContent { HomeWidgetTheme { FrostedGlassContent(preview = true) } }
    }
}

class FrostedGlassWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = FrostedGlassWidget()
}

internal object GlassStyle {
    const val ICE = "ice"
    const val CLEAR = "clear"
    const val SMOKED = "smoked"
}

private data class GlassPalette(
    val panelRes: Int,
    val pillRes: Int,
    val tileRes: Int,
    val fg: ColorProvider,
    val fgMuted: ColorProvider,
    val fgSubtle: ColorProvider,
    val accent: ColorProvider
)

private fun isDarkMode(context: Context): Boolean = when (HomeWidgets.themeMode(context)) {
    "DARK" -> true
    "LIGHT" -> false
    else -> (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
}

private fun glassPalette(context: Context, style: String): GlassPalette {
    val dark = isDarkMode(context)
    val panel = when (style) {
        GlassStyle.CLEAR -> if (dark) R.drawable.bg_frosted_glass_clear_dark else R.drawable.bg_frosted_glass_clear_light
        GlassStyle.SMOKED -> if (dark) R.drawable.bg_frosted_glass_smoked_dark else R.drawable.bg_frosted_glass_smoked_light
        else -> if (dark) R.drawable.bg_frosted_glass_ice_dark else R.drawable.bg_frosted_glass_ice_light
    }
    return if (dark) {
        GlassPalette(
            panelRes = panel,
            pillRes = R.drawable.bg_frosted_pill_dark,
            tileRes = R.drawable.bg_frosted_tile_dark,
            fg = fixed(0xFFF8FAFC),
            fgMuted = fixed(0xCCDCE6F5),
            fgSubtle = fixed(0x99CBD5E1),
            accent = fixed(0xFF93C5FD)
        )
    } else {
        GlassPalette(
            panelRes = panel,
            pillRes = R.drawable.bg_frosted_pill_light,
            tileRes = R.drawable.bg_frosted_tile_light,
            fg = fixed(0xFF0F172A),
            fgMuted = fixed(0xCC334155),
            fgSubtle = fixed(0x99475569),
            accent = fixed(0xFF3E6FE0)
        )
    }
}

private data class GlassQuickItem(
    val label: String,
    val glyph: Int,
    val tint: Long,
    val target: HomeLinks.Target
)

private val GLASS_ACTIONS = listOf(
    GlassQuickItem("Call", R.drawable.ic_voice_call, 0xFF4F7DF3, HomeLinks.Target.VoiceCall),
    GlassQuickItem("Jarvis", R.drawable.ic_jarvis_mic, 0xFF8B5CF6, HomeLinks.Target.Jarvis),
    GlassQuickItem("Chat", R.drawable.ic_home_add_chat, 0xFF0EA5E9, HomeLinks.Target.NewChat(null)),
    GlassQuickItem("Notes", R.drawable.ic_home_notes, 0xFFEC4899, HomeLinks.Target.OpenPage(HomeLinks.Page.NOTES)),
    GlassQuickItem("Monitor", R.drawable.ic_home_task, 0xFF10B981, HomeLinks.Target.Settings("REET_MONITOR")),
    GlassQuickItem("Term", R.drawable.ic_home_terminal, 0xFF64748B, HomeLinks.Target.OpenPage(HomeLinks.Page.TERMINAL))
)

@Composable
private fun FrostedGlassContent(preview: Boolean) {
    val ctx = LocalContext.current
    val prefs = LocalState.current as? Preferences
    val style = prefs?.get(WidgetKeys.GLASS_STYLE) ?: GlassStyle.ICE
    val showLabels = prefs?.get(WidgetKeys.LABELS) != "0"
    val showChats = prefs?.get(WidgetKeys.SHOW_CHATS) != "0"
    val hideTitles by HomePrefs.hideTitles.collectAsState()
    val snap by HomeSnapshot.widgetState.collectAsState()
    val data = snap ?: HomeData()
    val chats = (if (preview && data.chats.isEmpty()) SAMPLE_CHATS else data.chats)
        .sortedByDescending { it.updatedAt }
    val size = LocalSize.current
    val palette = glassPalette(ctx, style)

    Box(
        modifier = GlanceModifier
            .fillMaxSize()
            .appWidgetBackground()
            .cornerRadius(26.dp)
            .background(ImageProvider(palette.panelRes), contentScale = ContentScale.FillBounds)
    ) {
        when {
            // 1x1 / tiny: single glossy Live Call tile
            size.width < 115.dp && size.height < 115.dp -> TinyCallView(ctx, palette)
            // Compact vertical stack (1x2, 1x3...)
            size.width < 120.dp -> VerticalStripView(ctx, palette, size.height)
            // Short horizontal bar (2x1, 3x1, 4x1...)
            size.height < 106.dp -> HorizontalBarView(ctx, palette, size.width, showLabels)
            // Medium square / hub (2x2 .. 4x2)
            size.height < 215.dp || !showChats -> MediumHubView(ctx, palette, size.width, size.height, showLabels, chats)
            // Large dashboard (3x3 .. 5x5): header + Live Call + Ask Reet + actions + recent chats
            else -> LargeDashboardView(ctx, palette, size.width, size.height, showLabels, chats, hideTitles)
        }
    }
}

@Composable
private fun TinyCallView(ctx: Context, p: GlassPalette) {
    Column(
        GlanceModifier.fillMaxSize().clickable(open(ctx, HomeLinks.Target.VoiceCall)).padding(6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            GlanceModifier.size(44.dp).background(ImageProvider(R.drawable.bg_frosted_call_pill), contentScale = ContentScale.FillBounds),
            contentAlignment = Alignment.Center
        ) {
            Glyph(R.drawable.ic_voice_call, 22.dp, fixed(0xFFFFFFFF))
        }
    }
}

@Composable
private fun VerticalStripView(ctx: Context, p: GlassPalette, height: Dp) {
    val count = ((height - 16.dp) / 56.dp).toInt().coerceIn(2, GLASS_ACTIONS.size)
    Column(
        GlanceModifier.fillMaxSize().padding(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalAlignment = Alignment.CenterVertically
    ) {
        GLASS_ACTIONS.take(count).forEachIndexed { idx, item ->
            if (idx > 0) Spacer(GlanceModifier.height(6.dp))
            Box(
                GlanceModifier
                    .size(44.dp)
                    .background(
                        ImageProvider(if (idx == 0) R.drawable.bg_frosted_call_pill else p.tileRes),
                        contentScale = ContentScale.FillBounds
                    )
                    .clickable(open(ctx, item.target)),
                contentAlignment = Alignment.Center
            ) {
                Glyph(item.glyph, 20.dp, if (idx == 0) fixed(0xFFFFFFFF) else fixed(item.tint))
            }
        }
    }
}

@Composable
private fun HorizontalBarView(ctx: Context, p: GlassPalette, width: Dp, showLabels: Boolean) {
    val isWide = width >= 250.dp
    Row(
        GlanceModifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (isWide) {
            // Hero Live Call frosted gradient pill
            Row(
                GlanceModifier
                    .background(ImageProvider(R.drawable.bg_frosted_call_pill), contentScale = ContentScale.FillBounds)
                    .clickable(open(ctx, HomeLinks.Target.VoiceCall))
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Glyph(R.drawable.ic_voice_call, 18.dp, fixed(0xFFFFFFFF))
                Spacer(GlanceModifier.width(6.dp))
                Label("Live Call", 12.sp, fixed(0xFFFFFFFF), bold = true)
            }
            Spacer(GlanceModifier.width(8.dp))
            // Ask Reet frosted pill
            Row(
                GlanceModifier
                    .defaultWeight()
                    .background(ImageProvider(p.pillRes), contentScale = ContentScale.FillBounds)
                    .clickable(open(ctx, HomeLinks.Target.NewChat(null)))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Glyph(R.drawable.ic_home_add_chat, 16.dp, p.accent)
                Spacer(GlanceModifier.width(6.dp))
                Label("Ask Reet…", 12.sp, p.fgMuted)
            }
            Spacer(GlanceModifier.width(6.dp))
            GlassIconPill(ctx, p, R.drawable.ic_jarvis_mic, 0xFF8B5CF6, HomeLinks.Target.Jarvis, 38.dp)
            if (width >= 310.dp) {
                Spacer(GlanceModifier.width(6.dp))
                GlassIconPill(ctx, p, R.drawable.ic_home_notes, 0xFFEC4899, HomeLinks.Target.OpenPage(HomeLinks.Page.NOTES), 38.dp)
            }
        } else {
            // Compact 2x1 / 3x1 pill
            Row(
                GlanceModifier
                    .defaultWeight()
                    .background(ImageProvider(R.drawable.bg_frosted_call_pill), contentScale = ContentScale.FillBounds)
                    .clickable(open(ctx, HomeLinks.Target.VoiceCall))
                    .padding(horizontal = 10.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Glyph(R.drawable.ic_voice_call, 18.dp, fixed(0xFFFFFFFF))
                if (showLabels && width >= 175.dp) {
                    Spacer(GlanceModifier.width(5.dp))
                    Label("Live", 12.sp, fixed(0xFFFFFFFF), bold = true)
                }
            }
            Spacer(GlanceModifier.width(8.dp))
            GlassIconPill(ctx, p, R.drawable.ic_jarvis_mic, 0xFF8B5CF6, HomeLinks.Target.Jarvis, 40.dp)
            Spacer(GlanceModifier.width(6.dp))
            GlassIconPill(ctx, p, R.drawable.ic_home_add_chat, 0xFF0EA5E9, HomeLinks.Target.NewChat(null), 40.dp)
        }
    }
}

@Composable
private fun MediumHubView(
    ctx: Context,
    p: GlassPalette,
    width: Dp,
    height: Dp,
    showLabels: Boolean,
    chats: List<HomeChat>
) {
    val activeCount = chats.count { it.running }
    val cols = when {
        width >= 300.dp -> 4
        width >= 210.dp -> 3
        else -> 2
    }
    val hasAskBar = height >= 145.dp && width >= 190.dp
    val shown = GLASS_ACTIONS.filter { it.target != HomeLinks.Target.VoiceCall }.take(if (height >= 185.dp && cols >= 3) 4 else cols)

    Column(GlanceModifier.fillMaxSize().padding(14.dp)) {
        // Top header: brand + status + Live Call pill
        Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(GlanceModifier.defaultWeight()) {
                Label("Reet", 16.sp, p.fg, bold = true)
                Label(
                    if (activeCount > 0) "$activeCount active" else SimpleDateFormat("EEE, h:mm a", Locale.getDefault()).format(Date()),
                    11.sp,
                    p.fgSubtle
                )
            }
            LiveCallHeroButton(ctx, compact = width < 210.dp)
        }

        if (hasAskBar) {
            Spacer(GlanceModifier.height(10.dp))
            AskReetBar(ctx, p)
        }

        Spacer(GlanceModifier.defaultWeight())

        Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            shown.forEachIndexed { idx, item ->
                if (idx > 0) Spacer(GlanceModifier.width(8.dp))
                GlassActionTile(ctx, p, item, showLabels && height >= 125.dp, GlanceModifier.defaultWeight())
            }
        }
    }
}

@Composable
private fun LargeDashboardView(
    ctx: Context,
    p: GlassPalette,
    width: Dp,
    height: Dp,
    showLabels: Boolean,
    chats: List<HomeChat>,
    hideTitles: Boolean
) {
    val activeCount = chats.count { it.running }
    val clock = SimpleDateFormat("h:mm", Locale.getDefault()).format(Date())
    val date = SimpleDateFormat("EEE, MMM d", Locale.getDefault()).format(Date())
    val actionCount = if (width >= 290.dp) 4 else 3
    val chatSlots = ((height - 196.dp) / 48.dp).toInt().coerceIn(1, 4)

    Column(GlanceModifier.fillMaxSize().padding(14.dp)) {
        // Header with Clock + Live Call CTA
        Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(GlanceModifier.defaultWeight()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Label(clock, 24.sp, p.fg, bold = true)
                    Spacer(GlanceModifier.width(8.dp))
                    Label("Reet", 13.sp, p.accent, bold = true)
                }
                Label(
                    if (activeCount > 0) "$date · $activeCount working" else "$date · Ready",
                    11.sp,
                    p.fgSubtle
                )
            }
            LiveCallHeroButton(ctx, compact = width < 220.dp)
        }

        Spacer(GlanceModifier.height(10.dp))
        AskReetBar(ctx, p)
        Spacer(GlanceModifier.height(10.dp))

        Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            GLASS_ACTIONS.filter { it.target != HomeLinks.Target.VoiceCall }
                .take(actionCount)
                .forEachIndexed { idx, item ->
                    if (idx > 0) Spacer(GlanceModifier.width(8.dp))
                    GlassActionTile(ctx, p, item, showLabels, GlanceModifier.defaultWeight())
                }
        }

        if (chats.isNotEmpty()) {
            Spacer(GlanceModifier.height(10.dp))
            Label("RECENT", 10.sp, p.fgSubtle, bold = true, modifier = GlanceModifier.padding(start = 4.dp, bottom = 4.dp))
            chats.take(chatSlots).forEachIndexed { idx, chat ->
                if (idx > 0) Spacer(GlanceModifier.height(6.dp))
                GlassChatRow(ctx, p, chat, hideTitles)
            }
        }
    }
}

@Composable
private fun LiveCallHeroButton(ctx: Context, compact: Boolean) {
    Row(
        GlanceModifier
            .background(ImageProvider(R.drawable.bg_frosted_call_pill), contentScale = ContentScale.FillBounds)
            .clickable(open(ctx, HomeLinks.Target.VoiceCall))
            .padding(horizontal = if (compact) 11.dp else 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Glyph(R.drawable.ic_voice_call, 16.dp, fixed(0xFFFFFFFF))
        if (!compact) {
            Spacer(GlanceModifier.width(6.dp))
            Label("Live Call", 12.sp, fixed(0xFFFFFFFF), bold = true)
        }
    }
}

@Composable
private fun AskReetBar(ctx: Context, p: GlassPalette) {
    Row(
        GlanceModifier
            .fillMaxWidth()
            .background(ImageProvider(p.pillRes), contentScale = ContentScale.FillBounds)
            .clickable(open(ctx, HomeLinks.Target.NewChat(null)))
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Glyph(R.drawable.ic_home_add_chat, 16.dp, p.accent)
        Spacer(GlanceModifier.width(8.dp))
        Label("Ask Reet anything…", 12.sp, p.fgMuted, modifier = GlanceModifier.defaultWeight())
        Glyph(R.drawable.ic_jarvis_mic, 16.dp, p.fgSubtle, GlanceModifier.clickable(open(ctx, HomeLinks.Target.Jarvis)))
    }
}

@Composable
private fun GlassIconPill(ctx: Context, p: GlassPalette, glyph: Int, tint: Long, target: HomeLinks.Target, size: Dp) {
    Box(
        GlanceModifier
            .size(size)
            .background(ImageProvider(p.pillRes), contentScale = ContentScale.FillBounds)
            .clickable(open(ctx, target)),
        contentAlignment = Alignment.Center
    ) {
        Glyph(glyph, 18.dp, fixed(tint))
    }
}

@Composable
private fun GlassActionTile(
    ctx: Context,
    p: GlassPalette,
    item: GlassQuickItem,
    showLabel: Boolean,
    modifier: GlanceModifier
) {
    Column(
        modifier
            .background(ImageProvider(p.tileRes), contentScale = ContentScale.FillBounds)
            .clickable(open(ctx, item.target))
            .padding(vertical = 8.dp, horizontal = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Image(
            ImageProvider(item.glyph),
            null,
            modifier = GlanceModifier.size(19.dp),
            colorFilter = ColorFilter.tint(fixed(item.tint))
        )
        if (showLabel) {
            Spacer(GlanceModifier.height(3.dp))
            Text(
                item.label,
                style = TextStyle(color = p.fg, fontSize = 10.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center),
                maxLines = 1
            )
        }
    }
}

@Composable
private fun GlassChatRow(ctx: Context, p: GlassPalette, chat: HomeChat, hideTitles: Boolean) {
    val target = HomeLinks.Target.Chat(chat.agentKind, chat.id)
    Row(
        GlanceModifier
            .fillMaxWidth()
            .background(ImageProvider(p.tileRes), contentScale = ContentScale.FillBounds)
            .clickable(open(ctx, target))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        ChatAvatar(chat, 24.dp, hideTitles)
        Spacer(GlanceModifier.width(8.dp))
        Column(GlanceModifier.defaultWeight()) {
            Label(shownTitle(chat, hideTitles), 12.sp, p.fg, bold = true)
        }
        Spacer(GlanceModifier.width(6.dp))
        Label(if (chat.running) "●" else ago(chat.updatedAt), 10.sp, if (chat.running) fixed(0xFF10B981) else p.fgSubtle)
    }
}
