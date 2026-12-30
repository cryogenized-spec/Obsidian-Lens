package com.obsidianlens.feature.searchmap

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.MyLocation
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.PublicOff
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Terrain
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.obsidianlens.core.design.MonoMd
import com.obsidianlens.core.design.MonoSm
import com.obsidianlens.core.design.ObsidianAsyncPhoto
import com.obsidianlens.core.design.ObsidianTheme
import com.obsidianlens.core.design.StatusPillChip
import com.obsidianlens.core.mediaindex.MediaItem
import com.obsidianlens.core.mediaindex.db.GeoNamesDatabaseManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.tan

/**
 * Aves Libre-inspired opt-in map layer model.
 * Defaults to [NONE_UNSELECTED] so zero external tile servers are ever contacted
 * until the user explicitly chooses a layer. Never references Google Maps.
 */
enum class MapLayerChoice(
    val displayName: String,
    val badgeLabel: String,
    val requiresExternalTiles: Boolean,
    val attribution: String,
) {
    NONE_UNSELECTED(
        displayName = "Not Selected",
        badgeLabel = "NO LAYER",
        requiresExternalTiles = false,
        attribution = "0 network calls • Choose layer to open map",
    ),
    OFFLINE_VECTOR_GRID(
        displayName = "Offline Vector Grid",
        badgeLabel = "OFFLINE GRID",
        requiresExternalTiles = false,
        attribution = "100% on-device Canvas • 0 network calls",
    ),
    OSM_STANDARD(
        displayName = "OpenStreetMap Standard",
        badgeLabel = "OSM OPT-IN",
        requiresExternalTiles = true,
        attribution = "© OpenStreetMap contributors (opt-in tiles)",
    ),
    OSM_TOPO(
        displayName = "OpenTopoMap Terrain",
        badgeLabel = "TOPO OPT-IN",
        requiresExternalTiles = true,
        attribution = "© OpenTopoMap / OSM contributors (opt-in tiles)",
    ),
}

data class GeoPhotoCluster(
    val id: String,
    val centerLat: Double,
    val centerLon: Double,
    val locationLabel: String,
    val items: List<MediaItem>,
) {
    val coverItem: MediaItem get() = items.first()
}

object OptInGeoMapPolicy {

    /**
     * Returns an OSM slippy-tile URL ONLY when the user has explicitly opted into an
     * OpenStreetMap layer. Returns `null` for [MapLayerChoice.NONE_UNSELECTED] and
     * [MapLayerChoice.OFFLINE_VECTOR_GRID]. Zero Google Maps URLs exist anywhere.
     */
    fun tileUrlFor(layer: MapLayerChoice, zoom: Int, tileX: Int, tileY: Int): String? {
        val z = zoom.coerceIn(0, 18)
        val n = 1 shl z
        if (tileY !in 0 until n) return null
        val wrappedX = ((tileX % n) + n) % n
        return when (layer) {
            MapLayerChoice.NONE_UNSELECTED,
            MapLayerChoice.OFFLINE_VECTOR_GRID -> null
            MapLayerChoice.OSM_STANDARD -> "https://tile.openstreetmap.org/$z/$wrappedX/$tileY.png"
            MapLayerChoice.OSM_TOPO -> "https://a.tile.opentopomap.org/$z/$wrappedX/$tileY.png"
        }
    }

    /**
     * Web Mercator normalized coordinates `[0..1, 0..1]`.
     */
    fun latLonToNormalizedMercator(lat: Double, lon: Double): Pair<Double, Double> {
        val clampedLat = lat.coerceIn(-85.0, 85.0)
        val x = (lon + 180.0) / 360.0
        val latRad = Math.toRadians(clampedLat)
        val y = (1.0 - ln(tan(latRad) + 1.0 / cos(latRad)) / PI) / 2.0
        return x.coerceIn(0.0, 1.0) to y.coerceIn(0.0, 1.0)
    }

    /**
     * Spatial grid clustering that scales cluster granularity with map zoom level.
     */
    fun clusterGeotaggedItems(
        items: List<MediaItem>,
        zoomLevel: Float,
    ): List<GeoPhotoCluster> {
        val geotagged = items.mapNotNull { item ->
            val latLon = item.resolvedLatLon() ?: return@mapNotNull null
            item to latLon
        }
        if (geotagged.isEmpty()) return emptyList()

        // Cell width in degrees shrinks as zoom increases
        val cellDegrees = (40.0 / 2.0.pow((zoomLevel - 1f).toDouble().coerceAtLeast(0.0)))
            .coerceIn(0.02, 24.0)

        val buckets = LinkedHashMap<String, MutableList<Pair<MediaItem, Pair<Double, Double>>>>()
        for (entry in geotagged) {
            val (lat, lon) = entry.second
            val gx = floor((lon + 180.0) / cellDegrees).toInt()
            val gy = floor((lat + 90.0) / cellDegrees).toInt()
            val key = "${gx}_$gy"
            buckets.getOrPut(key) { mutableListOf() }.add(entry)
        }

        return buckets.entries.map { (key, entries) ->
            val avgLat = entries.map { it.second.first }.average()
            val avgLon = entries.map { it.second.second }.average()
            val itemsInCluster = entries.map { it.first }
            val label = itemsInCluster.first().locationName.ifBlank {
                String.format(Locale.US, "%.2f°, %.2f°", avgLat, avgLon)
            }
            GeoPhotoCluster(
                id = "geo_cluster_$key",
                centerLat = avgLat,
                centerLon = avgLon,
                locationLabel = label,
                items = itemsInCluster,
            )
        }
    }
}

@Composable
fun OptInGeoMapScreen(
    items: List<MediaItem>,
    selectedLayer: MapLayerChoice,
    onSelectLayer: (MapLayerChoice) -> Unit,
    onClose: () -> Unit,
    onMediaClick: (MediaItem) -> Unit,
) {
    BackHandler(onBack = onClose)

    val colors = MaterialTheme.colorScheme
    val ext = ObsidianTheme.colors
    val context = LocalContext.current
    val hasInternet = remember(context) { GeoNamesDatabaseManager.hasInternetPermission(context) }

    val geotaggedItems = remember(items) {
        items.filter { !it.isTrashed && !it.isInVault && it.resolvedLatLon() != null }
    }

    var showLayerPicker by remember(selectedLayer) {
        mutableStateOf(selectedLayer == MapLayerChoice.NONE_UNSELECTED)
    }

    Surface(
        modifier = Modifier.fillMaxSize(),
        color = colors.background,
    ) {
        if (selectedLayer == MapLayerChoice.NONE_UNSELECTED || showLayerPicker) {
            MapLayerPrivacyPrompt(
                geotaggedCount = geotaggedItems.size,
                currentLayer = selectedLayer,
                hasInternetPermission = hasInternet,
                onSelectLayer = { choice ->
                    onSelectLayer(choice)
                    showLayerPicker = false
                },
                onClose = {
                    if (selectedLayer != MapLayerChoice.NONE_UNSELECTED) {
                        showLayerPicker = false
                    } else {
                        onClose()
                    }
                },
            )
        } else {
            InteractiveGeoMapCanvas(
                geotaggedItems = geotaggedItems,
                layer = if (selectedLayer.requiresExternalTiles && !hasInternet) MapLayerChoice.OFFLINE_VECTOR_GRID else selectedLayer,
                hasInternetPermission = hasInternet,
                onSwitchLayer = { showLayerPicker = true },
                onRevokeToOffline = { onSelectLayer(MapLayerChoice.OFFLINE_VECTOR_GRID) },
                onClose = onClose,
                onMediaClick = onMediaClick,
            )
        }
    }
}

@Composable
private fun MapLayerPrivacyPrompt(
    geotaggedCount: Int,
    currentLayer: MapLayerChoice,
    hasInternetPermission: Boolean,
    onSelectLayer: (MapLayerChoice) -> Unit,
    onClose: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val ext = ObsidianTheme.colors

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            IconButton(
                onClick = onClose,
                modifier = Modifier.testTag("map_privacy_back_button"),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                    contentDescription = "Back",
                    tint = colors.onSurface,
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Opt-In Photo Map",
                    style = MaterialTheme.typography.headlineMedium,
                    color = colors.onSurface,
                )
                Text(
                    text = "$geotaggedCount geotagged photos ready locally",
                    style = MonoSm,
                    color = ext.electricBlue,
                )
            }
        }

        Surface(
            shape = RoundedCornerShape(16.dp),
            color = ext.localOffline.copy(alpha = 0.12f),
            border = BorderStroke(1.dp, ext.localOffline.copy(alpha = 0.35f)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier.padding(14.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Shield,
                    contentDescription = null,
                    tint = ext.localOffline,
                    modifier = Modifier.size(22.dp),
                )
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "Privacy-First Map Consent",
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.onSurface,
                    )
                    Text(
                        text = "Obsidian Lens never makes silent Google Maps pings or fetches map tiles in the background. Pick an offline grid or, when available, explicitly opt into external map tiles.",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                }
            }
        }

        MapLayerOptionCard(
            choice = MapLayerChoice.OFFLINE_VECTOR_GRID,
            subtitle = "Approximate world outlines and real geotag clusters. No roads, terrain or online tiles.",
            badge = "RECOMMENDED • 0 NETWORK",
            badgeTint = ext.localOffline,
            selected = currentLayer == MapLayerChoice.OFFLINE_VECTOR_GRID,
            icon = Icons.Outlined.PublicOff,
            testTag = "map_layer_offline_vector",
            onClick = { onSelectLayer(MapLayerChoice.OFFLINE_VECTOR_GRID) },
        )

        if (hasInternetPermission) {
        MapLayerOptionCard(
            choice = MapLayerChoice.OSM_STANDARD,
            subtitle = if (hasInternetPermission) {
                "Opt-in slippy tiles from tile.openstreetmap.org. Your IP and requested tile coordinates are sent only when viewing this map."
            } else {
                "Libre offline build blocks INTERNET permission. Selecting OSM uses cached local tiles with Offline Vector Grid fallback."
            },
            badge = if (hasInternetPermission) "OPT-IN EXTERNAL TILES" else "LIBRE OFFLINE FALLBACK",
            badgeTint = ext.electricBlue,
            selected = currentLayer == MapLayerChoice.OSM_STANDARD,
            icon = Icons.Outlined.Public,
            testTag = "map_layer_osm_standard",
            onClick = { onSelectLayer(MapLayerChoice.OSM_STANDARD) },
        )

        MapLayerOptionCard(
            choice = MapLayerChoice.OSM_TOPO,
            subtitle = if (hasInternetPermission) {
                "Opt-in terrain contours from tile.opentopomap.org for outdoor and landscape shoots."
            } else {
                "Libre offline build blocks INTERNET permission. Falls back cleanly to the on-device vector graticule."
            },
            badge = if (hasInternetPermission) "OPT-IN TOPO TILES" else "LIBRE OFFLINE FALLBACK",
            badgeTint = ext.hdrRaw,
            selected = currentLayer == MapLayerChoice.OSM_TOPO,
            icon = Icons.Outlined.Terrain,
            testTag = "map_layer_osm_topo",
            onClick = { onSelectLayer(MapLayerChoice.OSM_TOPO) },
        )
        }
    }
}

@Composable
private fun MapLayerOptionCard(
    choice: MapLayerChoice,
    subtitle: String,
    badge: String,
    badgeTint: Color,
    selected: Boolean,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    testTag: String,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val ext = ObsidianTheme.colors
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = colors.surfaceContainer,
        border = BorderStroke(
            width = if (selected) 1.5.dp else 1.dp,
            color = if (selected) badgeTint else ext.glassBorder,
        ),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .testTag(testTag),
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(badgeTint.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = badgeTint,
                    modifier = Modifier.size(20.dp),
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = choice.displayName,
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.onSurface,
                    )
                }
                Text(
                    text = badge,
                    style = MonoSm,
                    color = badgeTint,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun InteractiveGeoMapCanvas(
    geotaggedItems: List<MediaItem>,
    layer: MapLayerChoice,
    hasInternetPermission: Boolean,
    onSwitchLayer: () -> Unit,
    onRevokeToOffline: () -> Unit,
    onClose: () -> Unit,
    onMediaClick: (MediaItem) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val ext = ObsidianTheme.colors
    val context = LocalContext.current

    // Default viewport centered around the geotagged items (e.g. Southern Africa / Global)
    val initialCenter = remember(geotaggedItems) {
        if (geotaggedItems.isEmpty()) {
            0.5f to 0.5f
        } else {
            val pts = geotaggedItems.mapNotNull { it.resolvedLatLon() }
                .map { (lat, lon) -> OptInGeoMapPolicy.latLonToNormalizedMercator(lat, lon) }
            val avgX = pts.map { it.first }.average().toFloat()
            val avgY = pts.map { it.second }.average().toFloat()
            avgX to avgY
        }
    }

    var zoomLevel by remember { mutableFloatStateOf(2.4f) }
    var centerNormX by remember { mutableFloatStateOf(initialCenter.first) }
    var centerNormY by remember { mutableFloatStateOf(initialCenter.second) }
    var selectedCluster by remember { mutableStateOf<GeoPhotoCluster?>(null) }

    val clusters = remember(geotaggedItems, zoomLevel) {
        OptInGeoMapPolicy.clusterGeotaggedItems(geotaggedItems, zoomLevel)
    }

    // Opt-in OSM tile cache (only active when user explicitly picked OSM + INTERNET is granted)
    val loadedTiles = remember(layer) { mutableStateMapOf<String, Bitmap>() }
    val intZoom = zoomLevel.roundToInt().coerceIn(1, 14)

    LaunchedEffect(layer, intZoom, centerNormX, centerNormY, hasInternetPermission) {
        if (!layer.requiresExternalTiles || !hasInternetPermission) return@LaunchedEffect
        val n = 1 shl intZoom
        val cx = floor(centerNormX * n).toInt()
        val cy = floor(centerNormY * n).toInt()
        withContext(Dispatchers.IO) {
            val tileCacheDir = File(context.cacheDir, "osm_tiles/${layer.name}/$intZoom")
            tileCacheDir.mkdirs()
            for (dx in -1..1) {
                for (dy in -1..1) {
                    val tx = ((cx + dx) % n + n) % n
                    val ty = cy + dy
                    if (ty !in 0 until n) continue
                    val key = "${intZoom}_${tx}_$ty"
                    if (loadedTiles.containsKey(key)) continue
                    val urlStr = OptInGeoMapPolicy.tileUrlFor(layer, intZoom, tx, ty) ?: continue
                    val bmp = fetchOrLoadCachedTile(tileCacheDir, tx, ty, urlStr)
                    if (bmp != null) {
                        loadedTiles[key] = bmp
                    }
                }
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0A0D14)),
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectTransformGestures { _, pan, zoom, _ ->
                        val nextZoom = (zoomLevel + (zoom - 1f) * 2.2f).coerceIn(1.2f, 12f)
                        val worldPx = size.width.toFloat() * 2f.pow(nextZoom - 1f)
                        zoomLevel = nextZoom
                        if (worldPx > 0f) {
                            centerNormX = (centerNormX - pan.x / worldPx).coerceIn(0.02f, 0.98f)
                            centerNormY = (centerNormY - pan.y / worldPx).coerceIn(0.05f, 0.95f)
                        }
                    }
                },
        ) {
            val density = LocalDensity.current
            val widthPx = with(density) { maxWidth.toPx() }
            val heightPx = with(density) { maxHeight.toPx() }
            val worldPx = widthPx * 2f.pow(zoomLevel - 1f)

            val gridLineColor = ext.electricBlue.copy(alpha = 0.14f)
            val landmassFill = Color(0xFF171D2B)
            val landmassStroke = ext.glassBorderStrong

            Canvas(modifier = Modifier.fillMaxSize()) {
                val halfW = size.width / 2f
                val halfH = size.height / 2f

                fun toScreen(normX: Double, normY: Double): Offset = Offset(
                    x = halfW + ((normX - centerNormX) * worldPx).toFloat(),
                    y = halfH + ((normY - centerNormY) * worldPx).toFloat(),
                )

                // Draw subtle stylized continent silhouettes in Mercator space (always offline)
                for (polygon in WORLD_CONTINENT_POLYGONS) {
                    val path = Path()
                    polygon.forEachIndexed { idx, (lat, lon) ->
                        val (nx, ny) = OptInGeoMapPolicy.latLonToNormalizedMercator(lat, lon)
                        val pt = toScreen(nx, ny)
                        if (idx == 0) path.moveTo(pt.x, pt.y) else path.lineTo(pt.x, pt.y)
                    }
                    path.close()
                    drawPath(path = path, color = landmassFill)
                    drawPath(path = path, color = landmassStroke, style = Stroke(width = 1.2f))
                }

                // Draw opted-in OSM tiles when fetched
                if (layer.requiresExternalTiles && loadedTiles.isNotEmpty()) {
                    val n = 1 shl intZoom
                    val tileSizePx = (worldPx / n.toFloat()).roundToInt().coerceAtLeast(1)
                    loadedTiles.forEach { (key, bmp) ->
                        val parts = key.split('_')
                        if (parts.size == 3 && parts[0].toIntOrNull() == intZoom) {
                            val tx = parts[1].toIntOrNull() ?: return@forEach
                            val ty = parts[2].toIntOrNull() ?: return@forEach
                            val topLeft = toScreen(tx.toDouble() / n, ty.toDouble() / n)
                            drawImage(
                                image = bmp.asImageBitmap(),
                                dstOffset = IntOffset(topLeft.x.roundToInt(), topLeft.y.roundToInt()),
                                dstSize = IntSize(tileSizePx + 1, tileSizePx + 1),
                                alpha = 0.88f,
                            )
                        }
                    }
                }

                // Draw crisp latitude/longitude graticules
                val lonStep = if (zoomLevel > 4f) 15 else 30
                var lon = -180
                while (lon <= 180) {
                    val (nx, _) = OptInGeoMapPolicy.latLonToNormalizedMercator(0.0, lon.toDouble())
                    val x = halfW + ((nx - centerNormX) * worldPx).toFloat()
                    if (x in -20f..(size.width + 20f)) {
                        drawLine(
                            color = gridLineColor,
                            start = Offset(x, 0f),
                            end = Offset(x, size.height),
                            strokeWidth = 1f,
                        )
                    }
                    lon += lonStep
                }
                val latStep = if (zoomLevel > 4f) 15 else 30
                var lat = -60
                while (lat <= 60) {
                    val (_, ny) = OptInGeoMapPolicy.latLonToNormalizedMercator(lat.toDouble(), 0.0)
                    val y = halfH + ((ny - centerNormY) * worldPx).toFloat()
                    if (y in -20f..(size.height + 20f)) {
                        drawLine(
                            color = gridLineColor,
                            start = Offset(0f, y),
                            end = Offset(size.width, y),
                            strokeWidth = if (lat == 0) 1.5f else 1f,
                        )
                    }
                    lat += latStep
                }
            }

            // Render clickable geotagged photo cluster markers
            val halfW = widthPx / 2f
            val halfH = heightPx / 2f
            val pinSizePx = with(density) { 52.dp.toPx() }

            clusters.forEach { cluster ->
                val (nx, ny) = OptInGeoMapPolicy.latLonToNormalizedMercator(
                    cluster.centerLat,
                    cluster.centerLon,
                )
                val screenX = halfW + ((nx - centerNormX) * worldPx).toFloat()
                val screenY = halfH + ((ny - centerNormY) * worldPx).toFloat()

                if (screenX in -pinSizePx..(widthPx + pinSizePx) &&
                    screenY in -pinSizePx..(heightPx + pinSizePx)
                ) {
                    val isSelected = selectedCluster?.id == cluster.id
                    Box(
                        modifier = Modifier
                            .offset {
                                IntOffset(
                                    (screenX - pinSizePx / 2f).roundToInt(),
                                    (screenY - pinSizePx / 2f).roundToInt(),
                                )
                            }
                            .size(52.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .border(
                                width = if (isSelected) 2.5.dp else 1.5.dp,
                                color = if (isSelected) ext.electricBlue else colors.onSurface,
                                shape = RoundedCornerShape(14.dp),
                            )
                            .clickable { selectedCluster = cluster }
                            .testTag("geo_pin_${cluster.id}"),
                    ) {
                        ObsidianAsyncPhoto(
                            contentUri = cluster.coverItem.contentUri,
                            remoteUrl = cluster.coverItem.remoteUrl,
                            fallbackRes = cluster.coverItem.fallbackRes,
                            preferLocalRes = cluster.coverItem.preferLocalRes,
                            contentDescription = cluster.locationLabel,
                            modifier = Modifier.fillMaxSize(),
                        )
                        if (cluster.items.size > 1) {
                            Surface(
                                color = ext.electricBlue,
                                shape = CircleShape,
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(3.dp),
                            ) {
                                Text(
                                    text = cluster.items.size.toString(),
                                    style = MonoSm,
                                    color = colors.background,
                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                                )
                            }
                        }
                    }
                }
            }
        }

        // Top glass header bar
        Surface(
            color = ext.glassTopBar,
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopCenter),
        ) {
            Column(
                modifier = Modifier
                    .statusBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    IconButton(
                        onClick = onClose,
                        modifier = Modifier.testTag("geo_map_close_button"),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = "Close map",
                            tint = colors.onSurface,
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = layer.displayName,
                            style = MaterialTheme.typography.titleMedium,
                            color = colors.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "${geotaggedItems.size} photos • ${clusters.size} clusters",
                            style = MonoSm,
                            color = colors.onSurfaceVariant,
                        )
                    }
                    StatusPillChip(
                        label = layer.badgeLabel,
                        icon = if (layer.requiresExternalTiles) Icons.Outlined.Public else Icons.Outlined.PublicOff,
                        tint = if (layer.requiresExternalTiles) ext.electricBlue else ext.localOffline,
                    )
                    IconButton(
                        onClick = onSwitchLayer,
                        modifier = Modifier.testTag("geo_map_switch_layer_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Layers,
                            contentDescription = "Switch map layer",
                            tint = colors.onSurface,
                        )
                    }
                }
                if (layer.requiresExternalTiles) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = if (hasInternetPermission) {
                                layer.attribution
                            } else {
                                "Libre offline build • showing on-device vector layer"
                            },
                            style = MonoSm,
                            color = colors.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        TextButton(
                            onClick = onRevokeToOffline,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("geo_map_revoke_osm_button"),
                        ) {
                            Text("OFFLINE MODE", style = MonoSm, color = ext.localOffline)
                        }
                    }
                }
            }
        }

        // Right-side zoom & fit controls
        Column(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .padding(end = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            MapControlIconButton(
                icon = Icons.Outlined.Add,
                contentDescription = "Zoom in",
                testTag = "geo_map_zoom_in",
                onClick = { zoomLevel = (zoomLevel + 1.0f).coerceAtMost(12f) },
            )
            MapControlIconButton(
                icon = Icons.Outlined.Remove,
                contentDescription = "Zoom out",
                testTag = "geo_map_zoom_out",
                onClick = { zoomLevel = (zoomLevel - 1.0f).coerceAtLeast(1.2f) },
            )
            MapControlIconButton(
                icon = Icons.Outlined.MyLocation,
                contentDescription = "Recenter map",
                testTag = "geo_map_recenter",
                onClick = {
                    centerNormX = initialCenter.first
                    centerNormY = initialCenter.second
                    zoomLevel = 2.4f
                },
            )
        }

        // Bottom cluster preview card or attribution pill
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            selectedCluster?.let { activeCluster ->
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = colors.surface.copy(alpha = 0.94f),
                    border = BorderStroke(1.dp, ext.glassBorderStrong),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = activeCluster.locationLabel,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = colors.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = String.format(
                                        Locale.US,
                                        "%.3f°, %.3f° • %d photo(s)",
                                        activeCluster.centerLat,
                                        activeCluster.centerLon,
                                        activeCluster.items.size,
                                    ),
                                    style = MonoSm,
                                    color = ext.electricBlue,
                                )
                            }
                            TextButton(
                                onClick = { selectedCluster = null },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text("CLOSE", style = MonoSm, color = colors.onSurfaceVariant)
                            }
                        }

                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            contentPadding = PaddingValues(end = 4.dp),
                        ) {
                            items(activeCluster.items, key = { it.id }) { item ->
                                Surface(
                                    onClick = { onMediaClick(item) },
                                    shape = RoundedCornerShape(10.dp),
                                    color = colors.surfaceContainer,
                                    border = BorderStroke(1.dp, ext.glassBorder),
                                    modifier = Modifier.size(84.dp),
                                ) {
                                    ObsidianAsyncPhoto(
                                        contentUri = item.contentUri,
                                        remoteUrl = item.remoteUrl,
                                        fallbackRes = item.fallbackRes,
                                        preferLocalRes = item.preferLocalRes,
                                        contentDescription = item.title,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                }
                            }
                        }
                    }
                }
            } ?: run {
                Surface(
                    shape = CircleShape,
                    color = colors.surface.copy(alpha = 0.9f),
                    border = BorderStroke(1.dp, ext.glassBorder),
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                ) {
                    Text(
                        text = "${layer.attribution} • Pinch to zoom, tap any pin",
                        style = MonoSm,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun MapControlIconButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    testTag: String,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val ext = ObsidianTheme.colors
    Surface(
        shape = CircleShape,
        color = colors.surface.copy(alpha = 0.9f),
        border = BorderStroke(1.dp, ext.glassBorderStrong),
    ) {
        IconButton(
            onClick = onClick,
            modifier = Modifier.testTag(testTag),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = colors.onSurface,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

private fun fetchOrLoadCachedTile(
    cacheDir: File,
    tx: Int,
    ty: Int,
    urlStr: String,
): Bitmap? {
    val tileFile = File(cacheDir, "${tx}_$ty.png")
    if (tileFile.exists() && tileFile.length() > 0L) {
        return BitmapFactory.decodeFile(tileFile.absolutePath)
    }
    return runCatching {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            connectTimeout = 5_000
            readTimeout = 8_000
            setRequestProperty("User-Agent", "ObsidianLens-OptInMap/1.0")
        }
        try {
            if (conn.responseCode !in 200..299) return@runCatching null
            val bytes = conn.inputStream.use { it.readBytes() }
            if (bytes.isEmpty()) return@runCatching null
            tileFile.writeBytes(bytes)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } finally {
            conn.disconnect()
        }
    }.getOrNull()
}

// Lightweight stylized landmass silhouettes for 100% offline vector map context (zero binary assets)
private val WORLD_CONTINENT_POLYGONS: List<List<Pair<Double, Double>>> = listOf(
    // Africa
    listOf(
        35.0 to -6.0, 37.0 to 10.0, 31.0 to 32.0, 12.0 to 44.0, 10.0 to 51.0,
        -10.0 to 40.0, -26.0 to 33.0, -34.5 to 20.0, -28.0 to 16.0, -15.0 to 12.0,
        5.0 to 9.0, 5.0 to -8.0, 15.0 to -17.0, 28.0 to -13.0,
    ),
    // Europe
    listOf(
        36.0 to -9.0, 43.0 to -9.0, 48.0 to -5.0, 51.0 to 2.0, 58.0 to 5.0,
        70.0 to 20.0, 68.0 to 42.0, 55.0 to 40.0, 45.0 to 38.0, 41.0 to 28.0,
        38.0 to 16.0, 44.0 to 8.0, 37.0 to -2.0,
    ),
    // Asia
    listOf(
        42.0 to 29.0, 55.0 to 42.0, 72.0 to 80.0, 70.0 to 140.0, 60.0 to 165.0,
        43.0 to 142.0, 35.0 to 140.0, 22.0 to 120.0, 10.0 to 106.0, 1.0 to 104.0,
        10.0 to 98.0, 22.0 to 89.0, 8.0 to 77.0, 24.0 to 67.0, 26.0 to 56.0,
        14.0 to 44.0, 32.0 to 35.0,
    ),
    // North America
    listOf(
        70.0 to -160.0, 70.0 to -95.0, 55.0 to -60.0, 45.0 to -64.0, 30.0 to -81.0,
        25.0 to -80.0, 29.0 to -95.0, 18.0 to -95.0, 8.0 to -78.0, 15.0 to -93.0,
        23.0 to -106.0, 33.0 to -118.0, 49.0 to -125.0, 60.0 to -148.0,
    ),
    // South America
    listOf(
        11.0 to -75.0, 10.0 to -62.0, 0.0 to -50.0, -7.0 to -35.0, -23.0 to -42.0,
        -35.0 to -55.0, -54.0 to -68.0, -45.0 to -75.0, -18.0 to -71.0, -5.0 to -81.0,
    ),
    // Australia
    listOf(
        -12.0 to 131.0, -12.0 to 142.0, -24.0 to 153.0, -37.0 to 150.0,
        -38.0 to 140.0, -32.0 to 132.0, -35.0 to 116.0, -22.0 to 114.0,
    ),
)
