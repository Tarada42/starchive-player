package com.starchive.player.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.starchive.player.data.Artist
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * DJ profile as returned by the webapp's /api/dj-profile endpoint: bio, socials, avatar,
 * live status and follower count in one call.
 */
private data class DjProfile(
    val dj: String,
    val displayName: String?,
    val avatarUrl: String?,
    val bio: String?,
    val socials: Map<String, String>,
    val live: LiveInfo?,
    val followers: Int?,
    val error: String?,
)

private data class LiveInfo(
    val title: String?,
    val game: String?,
    val viewers: Int,
)

/** A DJ's archive summary: how many sets, and which one is newest. */
private data class DjArchive(
    val sets: Int,
    val newestTitle: String?,
    val newestThumbUrl: String?,
    val newestSize: String?,
    val newestDateMillis: Long?,
)

private sealed interface AboutUiState {
    data object Loading : AboutUiState
    data class Success(val profile: DjProfile, val archive: DjArchive?) : AboutUiState
    data class Error(val message: String) : AboutUiState
}

@Composable
fun AboutDjScreen(
    artist: Artist,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var state by remember(artist.id) { mutableStateOf<AboutUiState>(AboutUiState.Loading) }

    LaunchedEffect(artist.id) {
        state = AboutUiState.Loading
        state = withContext(Dispatchers.IO) {
            runCatching {
                val profile = fetchDjProfile(artist.id)
                val archive = runCatching { fetchArchive(artist.id) }.getOrNull()
                profile to archive
            }.fold(
                onSuccess = { (profile, archive) ->
                    if (!profile.error.isNullOrBlank()) {
                        AboutUiState.Error(profile.error)
                    } else {
                        AboutUiState.Success(profile, archive)
                    }
                },
                onFailure = { AboutUiState.Error(it.message ?: "Could not load DJ profile") },
            )
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
    ) {
        when (val s = state) {
            AboutUiState.Loading -> Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) { CircularProgressIndicator() }

            is AboutUiState.Error -> Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = s.message,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyLarge,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    text = artist.displayName,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                )
            }

            is AboutUiState.Success -> AboutContent(
                artist = artist,
                profile = s.profile,
                archive = s.archive,
                onBack = onBack,
                onOpenLink = { url -> openWebLink(context, url) },
            )
        }
    }
}

@Composable
private fun AboutContent(
    artist: Artist,
    profile: DjProfile,
    archive: DjArchive?,
    onBack: () -> Unit,
    onOpenLink: (String) -> Unit,
) {
    val imageUrl = profile.avatarUrl ?: artist.bestImageUrl
    val links = remember(profile.socials) {
        profile.socials
            .filterValues { it.isNotBlank() }
            .toList()
            .sortedWith(
                compareBy(
                    { (key, _) -> if (key.equals("twitch", true)) 0 else 1 },
                    { (key, _) -> key },
                )
            )
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 28.dp),
    ) {
        item {
            HeroHeader(
                name = profile.displayName ?: artist.displayName,
                handle = twitchHandle(profile, artist.id),
                imageUrl = imageUrl,
                live = profile.live != null,
                onBack = onBack,
            )
        }

        item {
            StatsRow(
                sets = archive?.sets,
                latestDateMillis = archive?.newestDateMillis,
                followers = profile.followers,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 14.dp),
            )
        }

        profile.live?.let { live ->
            item {
                LiveCard(live = live, modifier = Modifier.padding(horizontal = 12.dp))
            }
        }

        archive?.let { a ->
            if (a.newestTitle != null) {
                item {
                    SectionLabel("LATEST SET")
                    LatestSetRow(archive = a, modifier = Modifier.padding(horizontal = 12.dp))
                }
            }
        }

        if (!profile.bio.isNullOrBlank()) {
            item {
                SectionLabel("ABOUT")
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant,
                    ),
                ) {
                    Text(
                        text = profile.bio,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
        }

        if (links.isNotEmpty()) {
            item {
                SectionLabel("LINKS")
                Column(
                    modifier = Modifier.padding(horizontal = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    links.forEach { (key, url) ->
                        SocialLinkItem(
                            label = socialLabel(key),
                            url = url,
                            onClick = { onOpenLink(url) },
                        )
                    }
                }
            }
        }

        item {
            Text(
                text = "Loaded once from the archive — opening this screen downloads nothing.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 18.dp),
            )
        }
    }
}

@Composable
private fun HeroHeader(
    name: String,
    handle: String?,
    imageUrl: String?,
    live: Boolean,
    onBack: () -> Unit,
) {
    val surface = MaterialTheme.colorScheme.background
    Box(modifier = Modifier.fillMaxWidth()) {
        Box(
            modifier = Modifier
                .height(212.dp)
                .fillMaxWidth(),
        ) {
            if (imageUrl != null) {
                AsyncImage(
                    model = imageUrl,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .blur(26.dp),
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                surface.copy(alpha = 0.35f),
                                surface.copy(alpha = 0.60f),
                                surface,
                            )
                        )
                    ),
            )
            IconButton(
                onClick = onBack,
                modifier = Modifier
                    .statusBarsPadding()
                    .padding(8.dp)
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(surface.copy(alpha = 0.45f)),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Back",
                    tint = MaterialTheme.colorScheme.onBackground,
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 148.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box {
                Box(
                    modifier = Modifier
                        .size(104.dp)
                        .clip(CircleShape)
                        .background(
                            Brush.linearGradient(
                                listOf(
                                    MaterialTheme.colorScheme.primary,
                                    MaterialTheme.colorScheme.secondary,
                                )
                            )
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    if (imageUrl != null) {
                        AsyncImage(
                            model = imageUrl,
                            contentDescription = name,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    } else {
                        Text(
                            text = name.take(2).uppercase(Locale.ROOT),
                            style = MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                    }
                }
                if (live) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .clip(RoundedCornerShape(9.dp))
                            .background(MaterialTheme.colorScheme.error)
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                    ) {
                        Text(
                            text = "LIVE",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onError,
                        )
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
            Text(
                text = name,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground,
                textAlign = TextAlign.Center,
            )
            if (handle != null) {
                Text(
                    text = handle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun StatsRow(
    sets: Int?,
    latestDateMillis: Long?,
    followers: Int?,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 13.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StatCell(label = "SETS", value = sets?.toString() ?: "—")
            VerticalSeparator()
            StatCell(label = "LATEST", value = latestDateMillis?.let(::shortDate) ?: "—")
            if (followers != null && followers > 0) {
                VerticalSeparator()
                StatCell(label = "FOLLOWERS", value = compactNumber(followers))
            }
        }
    }
}

@Composable
private fun RowScope.StatCell(label: String, value: String) {
    Column(
        modifier = Modifier.weight(1f),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun VerticalSeparator() {
    Box(
        modifier = Modifier
            .width(1.dp)
            .height(28.dp)
            .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
    )
}

@Composable
private fun LiveCard(live: LiveInfo, modifier: Modifier = Modifier) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
        ),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(
                text = buildString {
                    append("LIVE NOW")
                    if (live.viewers > 0) append(" · ${compactNumber(live.viewers)} watching")
                },
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
            live.title?.takeIf { it.isNotBlank() }?.let { title ->
                Spacer(Modifier.height(4.dp))
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 20.dp, top = 20.dp, bottom = 8.dp),
    )
}

@Composable
private fun LatestSetRow(archive: DjArchive, modifier: Modifier = Modifier) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        ListItem(
            headlineContent = {
                Text(
                    text = archive.newestTitle.orEmpty(),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            supportingContent = {
                val bits = listOfNotNull(archive.newestSize, archive.newestDateMillis?.let(::relativeDay))
                if (bits.isNotEmpty()) {
                    Text(
                        text = bits.joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            },
            leadingContent = {
                Box(
                    modifier = Modifier
                        .size(46.dp)
                        .clip(RoundedCornerShape(11.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                ) {
                    archive.newestThumbUrl?.let { thumb ->
                        AsyncImage(
                            model = thumb,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            },
            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surface),
        )
    }
}

@Composable
private fun SocialLinkItem(
    label: String,
    url: String,
    onClick: () -> Unit,
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        ListItem(
            headlineContent = {
                Text(
                    text = label,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            },
            supportingContent = {
                Text(
                    text = url,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            leadingContent = {
                Icon(
                    imageVector = Icons.Filled.OpenInBrowser,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                )
            },
            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surface),
        )
    }
}

// ---- formatting helpers -------------------------------------------------------

private fun twitchHandle(profile: DjProfile, fallbackId: String): String {
    val url = profile.socials["twitch"] ?: return fallbackId
    return url.removePrefix("https://").removePrefix("http://").removePrefix("www.").trimEnd('/')
}

private fun shortDate(millis: Long): String {
    val dt = java.time.Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault())
    return dt.format(DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH))
}

private fun relativeDay(millis: Long): String {
    val days = ((System.currentTimeMillis() - millis) / 86_400_000L).coerceAtLeast(0)
    return when {
        days == 0L -> "today"
        days == 1L -> "yesterday"
        days in 2L..13L -> "$days days ago"
        else -> shortDate(millis)
    }
}

private fun compactNumber(value: Int): String = when {
    value >= 1_000_000 -> "%.1fM".format(Locale.ROOT, value / 1_000_000.0)
    value >= 1_000 -> "%.1fk".format(Locale.ROOT, value / 1_000.0)
    else -> value.toString()
}

private fun socialLabel(key: String): String = when (key.lowercase(Locale.ROOT)) {
    "twitch" -> "Twitch"
    "x", "twitter" -> "X"
    "instagram" -> "Instagram"
    "youtube" -> "YouTube"
    "discord" -> "Discord"
    "tiktok" -> "TikTok"
    "website" -> "Website"
    else -> key.replaceFirstChar { it.uppercase() }
}

// ---- network ------------------------------------------------------------------

private val httpClient: OkHttpClient by lazy {
    OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()
}

private fun getJsonObject(url: String): JSONObject {
    val request = Request.Builder()
        .url(url)
        .header("User-Agent", "STArchivePlayer/1.0 (Android)")
        .build()
    httpClient.newCall(request).execute().use { response ->
        if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
        return JSONObject(response.body?.string() ?: "{}")
    }
}

private fun getJsonArray(url: String): JSONArray {
    val request = Request.Builder()
        .url(url)
        .header("User-Agent", "STArchivePlayer/1.0 (Android)")
        .build()
    httpClient.newCall(request).execute().use { response ->
        if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
        return JSONArray(response.body?.string() ?: "[]")
    }
}

/** org.json returns the string "null" for a JSON null; treat that as absent. */
private fun JSONObject.text(key: String): String? =
    if (isNull(key)) null else optString(key).takeIf { it.isNotBlank() && it != "null" }

private suspend fun fetchDjProfile(username: String): DjProfile = withContext(Dispatchers.IO) {
    val json = getJsonObject("https://webapp.streambox.space/api/dj-profile?dj=$username")
    val socialsObj = json.optJSONObject("socials") ?: JSONObject()
    val socials = mutableMapOf<String, String>()
    socialsObj.keys().forEach { socials[it] = socialsObj.optString(it) }

    val profileObj = json.optJSONObject("profile")
    val liveObj = json.optJSONObject("live")
    val isLive = liveObj?.optBoolean("isLive") == true

    DjProfile(
        dj = json.optString("dj", username),
        displayName = profileObj?.text("displayName"),
        avatarUrl = profileObj?.text("avatar"),
        bio = json.text("bio"),
        socials = socials,
        live = if (isLive) {
            LiveInfo(
                title = liveObj?.text("title"),
                game = liveObj?.text("game"),
                viewers = liveObj?.optInt("viewers") ?: 0,
            )
        } else {
            null
        },
        followers = if (json.isNull("followers")) null else json.optInt("followers"),
        error = json.text("error"),
    )
}

/** Set count plus the newest set, from the same tracks endpoint the artist screen uses. */
private suspend fun fetchArchive(username: String): DjArchive = withContext(Dispatchers.IO) {
    val arr = getJsonArray("https://webapp.streambox.space/api/tracks?artist=$username")
    val newest = if (arr.length() > 0) arr.optJSONObject(0) else null
    val filename = newest?.optString("filename").orEmpty()
    val stamp = parseStem(filename)
    DjArchive(
        sets = arr.length(),
        newestTitle = newest?.text("title")
            ?: stamp?.format(DateTimeFormatter.ofPattern("d MMM yyyy — HH:mm", Locale.ENGLISH)),
        newestThumbUrl = newest?.text("thumbnailUrl") ?: newest?.text("pictureUrl"),
        newestSize = newest?.text("size"),
        newestDateMillis = stamp?.atZone(ZoneId.systemDefault())?.toInstant()?.toEpochMilli(),
    )
}

/** Sets are named `<dj>_yyyy-MM-dd-HH-mm.mp4`; pull the timestamp out of the stem. */
private fun parseStem(filename: String): LocalDateTime? {
    val match = Regex("""(\d{4})-(\d{2})-(\d{2})-(\d{2})-(\d{2})""").find(filename) ?: return null
    val (y, mo, d, h, mi) = match.destructured
    return runCatching {
        LocalDateTime.of(y.toInt(), mo.toInt(), d.toInt(), h.toInt(), mi.toInt())
    }.getOrNull()
}
