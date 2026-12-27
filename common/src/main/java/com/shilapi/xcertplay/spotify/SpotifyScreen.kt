// SPDX-License-Identifier: GPL-3.0-only
package com.shilapi.xcertplay.spotify

import android.view.Gravity
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.spotify.SpotifyException.Reason
import kotlinx.coroutines.delay

private class Colors(val back: Color, val ink: Color, val soft: Color, val line: Color, val fill: Color, val press: Color)

private val Night = Colors(Color.Black, Color.White, Color(0x99EBEBF5), Color(0xFF2C2C2E), Color(0xFF2C2C2E), Color(0xFF3A3A3C))
private val Day = Colors(Color(0xFFF2F2F7), Color.Black, Color(0x993C3C43), Color(0xFFD1D1D6), Color.White, Color(0xFFD9D9DE))
private val Green = Color(0xFF1ED760)
private val LocalColors = staticCompositionLocalOf { Night }

// Close to the iPhone's own typeface, which may not be shipped with another app.
private val Inter = FontFamily(Font(R.font.inter_regular, FontWeight.Normal), Font(R.font.inter_semibold, FontWeight.SemiBold))

private fun icon(path: String): ImageVector = ImageVector.Builder(defaultWidth = 24.dp, defaultHeight = 24.dp,
    viewportWidth = 24f, viewportHeight = 24f)
    .addPath(PathParser().parsePathString(path).toNodes(), fill = SolidColor(Color.Black)).build()

private object Icons {
    val play = icon("M8,5v14l11,-7z")
    val pause = icon("M6,19h4V5H6v14zM14,5v14h4V5h-4z")
    val next = icon("M4,18l8.5,-6L4,6v12zM12.5,18l8.5,-6 -8.5,-6v12z")
    val previous = icon("M11.5,18V6l-8.5,6 8.5,6zM20,18V6l-8.5,6 8.5,6z")
    val shuffle = icon("M10.59,9.17L5.41,4 4,5.41l5.17,5.17 1.42,-1.41zM14.5,4l2.04,2.04L4,18.59 5.41,20 17.96,7.46 20,9.5V4h-5.5zM14.83,13.41l-1.41,1.41 3.13,3.13L14.5,20H20v-5.5l-2.04,2.04 -3.13,-3.13z")
    val repeat = icon("M7,7h10v3l4,-4 -4,-4v3H5v6h2V7zM17,17H7v-3l-4,4 4,4v-3h12v-6h-2v4z")
    val back = icon("M15.41,7.41L14,6l-6,6 6,6 1.41,-1.41L10.83,12z")
    val chevron = icon("M10,6L8.59,7.41 13.17,12l-4.58,4.59L10,18l6,-6z")
    val home = icon("M10,20v-6h4v6h5v-8h3L12,3 2,12h3v8z")
    val library = icon("M4,4h2v16H4zM9,4h2v16H9zM13.2,4.6l1.9,-0.6 5,15.2 -1.9,0.6z")
    val search = icon("M15.5,14h-0.79l-0.28,-0.27C15.41,12.59 16,11.11 16,9.5 16,5.91 13.09,3 9.5,3S3,5.91 3,9.5 5.91,16 9.5,16c1.61,0 3.09,-0.59 4.23,-1.57l0.27,0.28v0.79l5,4.99L20.49,19l-4.99,-5zM9.5,14C7.01,14 5,11.99 5,9.5S7.01,5 9.5,5 14,7.01 14,9.5 11.99,14 9.5,14z")
    val heart = icon("M12,21.35l-1.45,-1.32C5.4,15.36 2,12.28 2,8.5 2,5.42 4.42,3 7.5,3c1.74,0 3.41,0.81 4.5,2.09C13.09,3.81 14.76,3 16.5,3 19.58,3 22,5.42 22,8.5c0,3.78 -3.4,6.86 -8.55,11.54L12,21.35z")
    val note = icon("M12,3v10.55c-0.59,-0.34 -1.27,-0.55 -2,-0.55 -2.21,0 -4,1.79 -4,4s1.79,4 4,4 4,-1.79 4,-4V7h4V3h-6z")
    val split = icon("M3,5v14h18V5H3zM11.2,17H5V7h6.2v10zM19,17h-6.2V7H19v10z")
    val speaker = icon("M17,2H7C5.9,2 5,2.9 5,4v16c0,1.1 0.9,2 2,2h10c1.1,0 2,-0.9 2,-2V4C19,2.9 18.1,2 17,2zM12,4.5a1.5,1.5 0,1 1,0 3a1.5,1.5 0,1 1,0 -3zM12,19.5a4.5,4.5 0,1 1,0 -9a4.5,4.5 0,1 1,0 9z")
    val bars = icon("M4,10h2v4H4zM8,6h2v12H8zM12,3h2v18h-2zM16,7h2v10h-2zM20,10h2v4h-2z")
}

enum class DockChange { NARROWER, WIDER, SHAPE, DONE }

private val DOCK = 49.dp
/** Apple's round buttons and tab bar at the top of the screen, and their distance to its edges. */
private val TOP = 36.dp
private val GAP = 4.dp

/**
 * Spotify, laid out like an iPhone app in CarPlay. [pointPixels] is the size of one CarPlay point on this screen,
 * so rows and text have CarPlay's size whatever density the head unit reports.
 */
@Composable
fun SpotifyScreen(
    model: SpotifyModel,
    night: Boolean,
    pointPixels: Float,
    signedIn: Boolean,
    openSettings: () -> Unit,
    wakePhone: () -> Unit,
    split: (() -> Unit)? = null,
    /** The side of the screen that CarPlay's dock takes, as an android.view.Gravity, or null beside CarPlay. */
    dock: Int? = null,
    /** Set while the driver matches this screen to CarPlay's dock. */
    adjust: ((DockChange) -> Unit)? = null,
) {
    CompositionLocalProvider(LocalColors provides if (night) Night else Day,
        LocalDensity provides Density(pointPixels, 1f)) {
        Box(Modifier.fillMaxSize().background(LocalColors.current.back)
            .pointerInput(Unit) { detectTapGestures { } }) {
            // The colour behind the text runs on under CarPlay's floating dock, as in Apple's own apps.
            if (signedIn && model.nowPlaying) Backdrop(model)
            Box(Modifier.fillMaxSize().padding(when (dock) {
                Gravity.LEFT -> PaddingValues(start = DOCK)
                Gravity.RIGHT -> PaddingValues(end = DOCK)
                Gravity.BOTTOM -> PaddingValues(bottom = DOCK)
                else -> PaddingValues()
            })) {
            when {
                !signedIn -> Message(stringResource(R.string.car_spotify_sign_in_first),
                    stringResource(R.string.car_spotify_open_settings), openSettings)
                model.nowPlaying -> NowPlaying(model, split)
                else -> Browser(model, split)
            }
            model.devices?.let { Devices(it, model) }
            model.notice?.let { Notice(it, model, openSettings, wakePhone) }
            adjust?.let { Adjust(it) }
            }
        }
    }
}

@Composable
private fun Browser(model: SpotifyModel, split: (() -> Unit)?) = BoxWithConstraints(Modifier.fillMaxSize()) {
    // Beside CarPlay there is no room for the tabs' names.
    val names = maxWidth > 320.dp
    val list = model.opened.lastOrNull()
    Column {
        Row(Modifier.fillMaxWidth().padding(GAP).height(TOP), verticalAlignment = Alignment.CenterVertically) {
            if (list != null) {
                RoundButton(Icons.back, stringResource(R.string.car_spotify_back)) { model.back() }
                Words(list.of?.title.orEmpty(), 20.sp, bold = true, modifier = Modifier.weight(1f).padding(horizontal = 10.dp))
            } else {
                SplitButton(split)
                Box(Modifier.weight(1f), Alignment.Center) {
                    Row(Modifier.height(TOP).clip(CircleShape).background(LocalColors.current.fill).padding(horizontal = if (names) 5.dp else 3.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Tab(model, SpotifyModel.Tab.HOME, names, Icons.home, stringResource(R.string.car_spotify_home))
                        Tab(model, SpotifyModel.Tab.LIBRARY, names, Icons.library, stringResource(R.string.car_spotify_library))
                        Tab(model, SpotifyModel.Tab.SEARCH, names, Icons.search, stringResource(R.string.car_spotify_search))
                    }
                }
            }
            if (model.player?.item != null) {
                RoundButton(Icons.bars, stringResource(R.string.car_spotify_now_playing), Green) { model.nowPlaying = true }
            } else Spacer(Modifier.width(TOP))
        }
        when {
            list != null -> Items(model, list)
            model.tab == SpotifyModel.Tab.HOME -> Items(model, model.home)
            model.tab == SpotifyModel.Tab.LIBRARY -> Items(model, model.library)
            else -> Search(model)
        }
    }
}

/** Puts CarPlay and Spotify side by side, or gives Spotify the whole screen again. */
@Composable
private fun SplitButton(split: (() -> Unit)?) {
    if (split == null) Spacer(Modifier.width(TOP))
    else RoundButton(Icons.split, stringResource(R.string.car_spotify_split), action = split)
}

@Composable
private fun Tab(model: SpotifyModel, tab: SpotifyModel.Tab, named: Boolean, icon: ImageVector, name: String) {
    val colors = LocalColors.current
    val chosen = model.tab == tab
    Row(Modifier.height(26.dp).clip(CircleShape)
        .background(if (chosen) colors.press else Color.Transparent)
        .clickable { model.select(tab) }.semantics { contentDescription = name }.padding(horizontal = if (named) 12.dp else 5.dp), verticalAlignment = Alignment.CenterVertically) {
        Glyph(icon, 17.dp, if (chosen) Green else colors.soft)
        if (named) Words(name, 13.sp, Modifier.padding(start = 6.dp), bold = true, color = if (chosen) colors.ink else colors.soft)
    }
}

@Composable
private fun Items(model: SpotifyModel, list: SpotifyModel.ListState) {
    val problem = list.problem
    when {
        problem != null -> Message(stringResource(text(problem)), stringResource(R.string.car_spotify_retry)) {
            val of = list.of
            if (of != null) { model.back(); model.open(of) } else model.select(model.tab)
        }
        list.items.isEmpty() -> Message(stringResource(if (list.loading) R.string.car_spotify_loading else R.string.car_spotify_empty))
        else -> LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 8.dp)) {
            val of = list.of
            if (of != null && of.kind != SpotifyKind.ARTIST) item {
                ItemRow(Icons.play, stringResource(R.string.car_spotify_play_all), Green) { model.playAll(of, list) }
            }
            itemsIndexed(list.items) { index, item ->
                if (index == list.items.lastIndex && list.next != null) LaunchedEffect(list.items.size) { model.more(list) }
                ItemRow(model, item, list)
            }
        }
    }
}

@Composable
private fun ItemRow(model: SpotifyModel, item: SpotifyItem, list: SpotifyModel.ListState) {
    val colors = LocalColors.current
    val song = item.kind == SpotifyKind.TRACK || item.kind == SpotifyKind.EPISODE
    val current = song && model.player?.item?.uri == item.uri
    RowFrame({ if (song) model.play(item, list) else model.open(item) }) {
        if (item.kind == SpotifyKind.LIKED) Box(Modifier.size(34.dp).clip(RoundedCornerShape(4.dp))
            .background(Brush.linearGradient(listOf(Color(0xFF450AF5), Color(0xFFC4EFD9)))), Alignment.Center) {
            Glyph(Icons.heart, 19.dp, Color.White)
        } else Cover(item.image, 34.dp, if (item.kind == SpotifyKind.ARTIST) 17.dp else 4.dp)
        Column(Modifier.weight(1f).padding(start = 12.dp, end = 8.dp)) {
            Words(item.title, 16.sp, color = if (current) Green else colors.ink)
            if (item.subtitle.isNotEmpty()) Words(item.subtitle, 13.sp, color = colors.soft)
        }
        if (current) Glyph(Icons.bars, 18.dp, Green)
        if (!song) Glyph(Icons.chevron, 20.dp, colors.soft)
    }
}

@Composable
private fun ItemRow(icon: ImageVector, title: String, tint: Color, action: () -> Unit) = RowFrame(action) {
    Box(Modifier.size(34.dp).clip(CircleShape).background(tint), Alignment.Center) { Glyph(icon, 22.dp, Color.Black) }
    Words(title, 16.sp, bold = true, modifier = Modifier.weight(1f).padding(start = 12.dp))
}

@Composable
private fun RowFrame(action: () -> Unit, content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
    val colors = LocalColors.current
    val touch = remember { MutableInteractionSource() }
    val pressed by touch.collectIsPressedAsState()
    Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp).clip(RoundedCornerShape(8.dp))
        .background(if (pressed) colors.press else Color.Transparent)
        .clickable(touch, indication = null, onClick = action)) {
        Row(Modifier.fillMaxWidth().height(44.5.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically, content = content)
        Box(Modifier.padding(start = 50.dp).fillMaxWidth().height(0.5.dp).background(colors.line))
    }
}

@Composable
private fun Search(model: SpotifyModel) = Column(Modifier.fillMaxSize()) {
    val colors = LocalColors.current
    val focus = LocalFocusManager.current
    var words by rememberSaveable { mutableStateOf("") }
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).height(38.dp).clip(RoundedCornerShape(10.dp))
        .background(colors.fill).padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Glyph(Icons.search, 18.dp, colors.soft)
        Box(Modifier.weight(1f).padding(start = 8.dp)) {
            if (words.isEmpty()) Words(stringResource(R.string.car_spotify_search_hint), 16.sp, color = colors.soft)
            BasicTextField(words, { words = it; model.search(it) }, Modifier.fillMaxWidth(), singleLine = true,
                textStyle = TextStyle(colors.ink, 16.sp, fontFamily = Inter), cursorBrush = SolidColor(Green),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }))
        }
    }
    if (words.isNotBlank()) Items(model, model.results)
}

/** The cover's colour over the whole screen. */
@Composable
private fun Backdrop(model: SpotifyModel) {
    val image = model.player?.item?.image
    val picture by produceState(SpotifyImages.cached(image), image) { value = image?.let { SpotifyImages.load(it) } }
    val tint = remember(picture) {
        picture?.let { Color(android.graphics.Bitmap.createScaledBitmap(it, 1, 1, true).getPixel(0, 0)) } ?: Color.Transparent
    }
    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(tint.copy(alpha = tint.alpha * 0.6f), tint.copy(alpha = tint.alpha * 0.2f)))))
}

/** Apple's now playing screen: words and controls towards the driver, the cover on the other side. */
@Composable
private fun NowPlaying(model: SpotifyModel, split: (() -> Unit)?) = BoxWithConstraints(Modifier.fillMaxSize()) {
    val colors = LocalColors.current
    val player = model.player
    val item = player?.item
    val wide = maxWidth > maxHeight * 1.15f
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(GAP).height(TOP), verticalAlignment = Alignment.CenterVertically) {
            RoundButton(Icons.back, stringResource(R.string.car_spotify_back)) { model.back() }
            Row(Modifier.weight(1f).height(TOP).clickable { model.chooseDevice() }, Arrangement.Center, Alignment.CenterVertically) {
                Glyph(Icons.speaker, 14.dp, colors.soft)
                Words(player?.device ?: stringResource(R.string.car_spotify_devices), 12.sp, color = colors.soft, modifier = Modifier.padding(start = 5.dp))
            }
            SplitButton(split)
        }
        if (item == null || player == null) Message(stringResource(R.string.car_spotify_nothing))
        else {
            val cover = if (wide) minOf(this@BoxWithConstraints.maxHeight * 0.54f, this@BoxWithConstraints.maxWidth * 0.38f)
                else minOf(this@BoxWithConstraints.maxHeight - 232.dp, this@BoxWithConstraints.maxWidth - 48.dp)
            val controls: @Composable (Modifier) -> Unit = { modifier ->
                Column(modifier, Arrangement.Center, Alignment.CenterHorizontally) {
                    Words(item.title, 20.sp, bold = true, align = TextAlign.Center)
                    Words(item.subtitle, 14.sp, color = colors.soft, align = TextAlign.Center, modifier = Modifier.padding(top = 2.dp))
                    if (player.album.isNotEmpty()) Words(player.album, 13.sp, color = colors.soft, align = TextAlign.Center)
                    Row(Modifier.fillMaxWidth().padding(top = 8.dp), Arrangement.SpaceEvenly, Alignment.CenterVertically) {
                        Control(Icons.previous, R.string.car_spotify_previous, 31.dp, colors.ink, model::previous)
                        Control(if (player.playing) Icons.pause else Icons.play,
                            if (player.playing) R.string.car_spotify_pause else R.string.car_spotify_play, 38.dp, colors.ink, model::toggle)
                        Control(Icons.next, R.string.car_spotify_next, 31.dp, colors.ink, model::next)
                    }
                    Progress(model, player)
                }
            }
            if (wide) Row(Modifier.weight(1f).fillMaxWidth().padding(start = 12.dp, end = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                controls(Modifier.weight(1f).padding(end = 10.dp))
                Cover(item.image, cover, 6.dp)
            } else Column(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 14.dp), Arrangement.Center, Alignment.CenterHorizontally) {
                if (cover > 40.dp) Cover(item.image, cover, 6.dp)
                controls(Modifier.fillMaxWidth().padding(top = 8.dp))
            }
            Row(Modifier.fillMaxWidth().height(40.dp).padding(bottom = 4.dp), Arrangement.Center, Alignment.CenterVertically) {
                Control(Icons.shuffle, R.string.car_spotify_shuffle, 19.dp, if (player.shuffle) Green else colors.ink, model::shuffle)
                Spacer(Modifier.width(22.dp))
                Box(contentAlignment = Alignment.Center) {
                    Control(Icons.repeat, R.string.car_spotify_repeat, 19.dp, if (player.repeat != "off") Green else colors.ink, model::repeat)
                    if (player.repeat == "track") Words("1", 8.sp, bold = true, color = Green)
                }
            }
        }
    }
}

@Composable
private fun Progress(model: SpotifyModel, player: SpotifyPlayer) {
    val colors = LocalColors.current
    var now by remember { mutableLongStateOf(model.progressMillis()) }
    var dragged by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(player) { while (true) { now = model.progressMillis(); delay(500) } }
    val part = dragged ?: if (player.durationMillis > 0) now.toFloat() / player.durationMillis else 0f
    val shownMillis = (part * player.durationMillis).toLong()
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
    Words(clock(shownMillis), 11.sp, color = colors.soft, align = TextAlign.Center, modifier = Modifier.width(34.dp))
    BoxWithConstraints(Modifier.weight(1f).height(28.dp).pointerInput(player.item?.uri) {
        detectHorizontalDragGestures(
            onDragStart = { dragged = (it.x / size.width).coerceIn(0f, 1f) },
            onDragEnd = { dragged?.let { model.seek((it * player.durationMillis).toLong()) }; dragged = null },
            onDragCancel = { dragged = null },
        ) { change, _ -> dragged = (change.position.x / size.width).coerceIn(0f, 1f) }
    }, Alignment.CenterStart) {
        Box(Modifier.fillMaxWidth().height(if (dragged == null) 3.dp else 8.dp).clip(CircleShape).background(colors.soft.copy(alpha = 0.3f))) {
            Box(Modifier.fillMaxWidth(part.coerceIn(0f, 1f)).fillMaxHeight().background(colors.ink))
        }
    }
    Words("-" + clock(player.durationMillis - shownMillis), 11.sp, color = colors.soft, align = TextAlign.Center, modifier = Modifier.width(38.dp))
    }
}

@Composable
private fun Control(icon: ImageVector, name: Int, size: Dp, tint: Color, action: () -> Unit) {
    val touch = remember { MutableInteractionSource() }
    val pressed by touch.collectIsPressedAsState()
    val description = stringResource(name)
    Box(Modifier.size(minOf(54.dp, size + 18.dp)).clip(CircleShape).background(if (pressed) LocalColors.current.press else Color.Transparent)
        .clickable(touch, indication = null, onClick = action).semantics { contentDescription = description }, Alignment.Center) {
        Glyph(icon, size, tint)
    }
}

@Composable
private fun RoundButton(icon: ImageVector, name: String, tint: Color = LocalColors.current.ink, action: () -> Unit) =
    Box(Modifier.size(TOP).clip(CircleShape).background(LocalColors.current.fill).clickable(onClick = action)
        .semantics { contentDescription = name }, Alignment.Center) { Glyph(icon, 21.dp, tint) }

@Composable
private fun Notice(reason: Reason, model: SpotifyModel, openSettings: () -> Unit, wakePhone: () -> Unit) {
    // Nothing behind the message reacts, as with an iPhone alert.
    Box(Modifier.fillMaxSize().background(Color(0x66000000)).pointerInput(Unit) { detectTapGestures { model.notice = null } }, Alignment.Center) {
        Column(Modifier.widthIn(max = 255.dp).padding(8.dp).clip(RoundedCornerShape(30.dp)).background(Color(0xFF2C2C2E)).padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Words(stringResource(text(reason)), 15.sp, color = Color.White, lines = 5, align = TextAlign.Center)
            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (reason == Reason.NO_DEVICE) Pill(stringResource(R.string.car_spotify_wake)) { model.notice = null; wakePhone() }
                if (reason == Reason.SIGNED_OUT) Pill(stringResource(R.string.car_spotify_open_settings)) { model.notice = null; openSettings() }
                Pill(stringResource(R.string.car_spotify_ok)) { model.notice = null }
            }
        }
    }
}

/** Shown the first time, because only the driver sees where the iPhone draws its dock. */
@Composable
private fun Adjust(change: (DockChange) -> Unit) =
    Box(Modifier.fillMaxSize().background(LocalColors.current.back).pointerInput(Unit) { detectTapGestures { } }, Alignment.Center) {
        Column(Modifier.widthIn(max = 300.dp).padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Words(stringResource(R.string.car_overlay_adjust), 15.sp, lines = 4, align = TextAlign.Center)
            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Pill(stringResource(R.string.car_overlay_narrower)) { change(DockChange.NARROWER) }
                Pill(stringResource(R.string.car_overlay_wider)) { change(DockChange.WIDER) }
            }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Pill(stringResource(R.string.car_overlay_adjust_shape)) { change(DockChange.SHAPE) }
                Pill(stringResource(R.string.car_spotify_ok)) { change(DockChange.DONE) }
            }
        }
    }

@Composable
private fun Devices(devices: List<SpotifyDevice>, model: SpotifyModel) =
    Box(Modifier.fillMaxSize().background(Color(0x66000000)).pointerInput(Unit) { detectTapGestures { model.devices = null } }, Alignment.Center) {
        Column(Modifier.widthIn(max = 255.dp).padding(8.dp).clip(RoundedCornerShape(30.dp)).background(LocalColors.current.fill).padding(vertical = 10.dp)) {
            Words(stringResource(R.string.car_spotify_devices), 15.sp, bold = true, align = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp))
            devices.take(4).forEach { device ->
                Box(Modifier.fillMaxWidth().height(44.dp).clickable { model.use(device) }.padding(horizontal = 18.dp), Alignment.CenterStart) {
                    Words(device.name, 16.sp, color = if (device.active) Green else LocalColors.current.ink)
                }
            }
        }
    }

@Composable
private fun Message(words: String, button: String? = null, action: () -> Unit = {}) =
    Column(Modifier.fillMaxSize().padding(24.dp), Arrangement.Center, Alignment.CenterHorizontally) {
        Words(words, 16.sp, color = LocalColors.current.soft, lines = 6, align = TextAlign.Center)
        if (button != null) { Spacer(Modifier.height(16.dp)); Pill(button, action) }
    }

@Composable
private fun Pill(words: String, action: () -> Unit) =
    Box(Modifier.height(38.dp).clip(CircleShape).background(Green).clickable(onClick = action).padding(horizontal = 18.dp), Alignment.Center) {
        Words(words, 14.sp, bold = true, color = Color.Black)
    }

@Composable
private fun Cover(address: String?, size: Dp, radius: Dp) = key(address) {
    val picture by produceState(SpotifyImages.cached(address), address) { if (value == null && address != null) value = SpotifyImages.load(address) }
    Box(Modifier.size(size).clip(RoundedCornerShape(radius)).background(LocalColors.current.fill), Alignment.Center) {
        val shown = picture
        if (shown != null) Image(shown.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Glyph(Icons.note, size / 2, LocalColors.current.soft)
    }
}

@Composable
private fun Glyph(icon: ImageVector, size: Dp, tint: Color) =
    Image(rememberVectorPainter(icon), null, Modifier.size(size), colorFilter = ColorFilter.tint(tint))

@Composable
private fun Words(words: String, size: TextUnit, modifier: Modifier = Modifier, bold: Boolean = false,
    color: Color = LocalColors.current.ink, lines: Int = 1, align: TextAlign = TextAlign.Start) =
    BasicText(words, modifier, TextStyle(color, size, if (bold) FontWeight.SemiBold else FontWeight.Normal, fontFamily = Inter,
        textAlign = align, letterSpacing = (-0.2).sp), maxLines = lines, overflow = TextOverflow.Ellipsis)

private fun clock(millis: Long): String = (maxOf(0, millis) / 1000).let { "%d:%02d".format(it / 60, it % 60) }

private fun text(reason: Reason): Int = when (reason) {
    Reason.SIGNED_OUT -> R.string.car_spotify_problem_signed_out
    Reason.NO_DEVICE -> R.string.car_spotify_problem_device
    Reason.PREMIUM -> R.string.car_spotify_problem_premium
    Reason.BUSY -> R.string.car_spotify_problem_busy
    Reason.FAILED -> R.string.car_spotify_problem_failed
}
