package com.obsidianlens.core.mediaindex.db

import java.io.BufferedReader
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Spatial-grid offline GeoNames reverse geocoder.
 *
 * Ships with a tiny built-in fallback gazetteer (zero APK bloat, zero network calls) and
 * seamlessly scales up to the full GeoNames `cities1000` database (~170,000 towns) when the
 * user explicitly opts in via [GeoNamesDatabaseManager], answering nearest-city lookups in
 * O(1) microseconds using a 1° × 1° integer grid index.
 */
object OfflineGeoNamesIndex {

    data class CityRecord(
        val name: String,
        val countryCode: String,
        val lat: Double,
        val lon: Double,
        val population: Int = 0,
    ) {
        val displayLabel: String
            get() = if (countryCode.isNotBlank()) "$name, $countryCode" else name
    }

    private val builtInCities: List<CityRecord> = listOf(
        CityRecord("KwaDukuza", "ZA", -29.3282, 31.2940, 231_000),
        CityRecord("Ballito", "ZA", -29.5391, 31.2144, 42_000),
        CityRecord("Umhlanga", "ZA", -29.7279, 31.0844, 38_000),
        CityRecord("Durban", "ZA", -29.8587, 31.0218, 3_120_000),
        CityRecord("Drakensberg", "ZA", -29.3760, 29.4090, 12_000),
        CityRecord("Cape Town", "ZA", -33.9249, 18.4241, 4_618_000),
        CityRecord("Johannesburg", "ZA", -26.2041, 28.0473, 5_635_000),
        CityRecord("Pretoria", "ZA", -25.7479, 28.2293, 2_472_000),
        CityRecord("Shinjuku, Tokyo", "JP", 35.6938, 139.7034, 349_000),
        CityRecord("Tokyo", "JP", 35.6762, 139.6503, 13_960_000),
        CityRecord("Kyoto", "JP", 35.0116, 135.7681, 1_465_000),
        CityRecord("Osaka", "JP", 34.6937, 135.5023, 2_752_000),
        CityRecord("Seoul", "KR", 37.5665, 126.9780, 9_776_000),
        CityRecord("Singapore", "SG", 1.3521, 103.8198, 5_686_000),
        CityRecord("Sydney", "AU", -33.8688, 151.2093, 5_312_000),
        CityRecord("Melbourne", "AU", -37.8136, 144.9631, 5_078_000),
        CityRecord("London", "GB", 51.5072, -0.1276, 8_982_000),
        CityRecord("Paris", "FR", 48.8566, 2.3522, 2_161_000),
        CityRecord("Berlin", "DE", 52.5200, 13.4050, 3_645_000),
        CityRecord("Zurich", "CH", 47.3769, 8.5417, 421_000),
        CityRecord("Rome", "IT", 41.9028, 12.4964, 2_873_000),
        CityRecord("Barcelona", "ES", 41.3874, 2.1686, 1_620_000),
        CityRecord("Amsterdam", "NL", 52.3676, 4.9041, 872_000),
        CityRecord("Reykjavik", "IS", 64.1466, -21.9426, 135_000),
        CityRecord("New York", "US", 40.7128, -74.0060, 8_804_000),
        CityRecord("San Francisco", "US", 37.7749, -122.4194, 873_000),
        CityRecord("Los Angeles", "US", 34.0522, -118.2437, 3_898_000),
        CityRecord("Seattle", "US", 47.6062, -122.3321, 737_000),
        CityRecord("Chicago", "US", 41.8781, -87.6298, 2_746_000),
        CityRecord("Toronto", "CA", 43.6532, -79.3832, 2_794_000),
        CityRecord("Vancouver", "CA", 49.2827, -123.1207, 662_000),
        CityRecord("Dubai", "AE", 25.2048, 55.2708, 3_331_000),
        CityRecord("Mumbai", "IN", 19.0760, 72.8777, 12_442_000),
        CityRecord("Bengaluru", "IN", 12.9716, 77.5946, 8_443_000),
        CityRecord("Nairobi", "KE", -1.2921, 36.8219, 4_397_000),
        CityRecord("Cairo", "EG", 30.0444, 31.2357, 9_540_000),
        CityRecord("Sao Paulo", "BR", -23.5505, -46.6333, 12_325_000),
        CityRecord("Mexico City", "MX", 19.4326, -99.1332, 9_209_000),
    )

    @Volatile
    private var spatialGrid: Map<Int, List<CityRecord>> = buildGrid(builtInCities)

    @Volatile
    private var indexedCityCount: Int = builtInCities.size

    @Volatile
    private var customCities1000Loaded: Boolean = false

    val activeCityCount: Int get() = indexedCityCount
    val isCities1000Loaded: Boolean get() = customCities1000Loaded

    /**
     * Parses either:
     * - Full 19-column GeoNames `cities1000.txt` (`id \t name \t ascii \t alt \t lat \t lon \t ... \t cc \t ... \t pop`)
     * - Compact 5-column cached TSV (`name \t cc \t lat \t lon \t pop`)
     * and atomically swaps the 1°×1° spatial index in memory.
     */
    fun loadFromTsvReader(reader: BufferedReader): Int {
        val loaded = ArrayList<CityRecord>(16_384)
        reader.forEachLine { rawLine ->
            if (rawLine.isBlank() || rawLine.startsWith("#")) return@forEachLine
            val record = parseTsvLine(rawLine) ?: return@forEachLine
            loaded.add(record)
        }
        if (loaded.isEmpty()) return 0
        spatialGrid = buildGrid(loaded)
        indexedCityCount = loaded.size
        customCities1000Loaded = true
        return loaded.size
    }

    fun resetToBuiltIn() {
        spatialGrid = buildGrid(builtInCities)
        indexedCityCount = builtInCities.size
        customCities1000Loaded = false
    }

    internal fun parseTsvLine(line: String): CityRecord? {
        val parts = line.split('\t')
        return when {
            // Standard GeoNames cities1000.txt (19 tab-separated fields)
            parts.size >= 15 -> {
                val name = parts[1].ifBlank { parts[2] }.trim()
                val lat = parts[4].toDoubleOrNull() ?: return null
                val lon = parts[5].toDoubleOrNull() ?: return null
                val country = parts[8].trim()
                val pop = parts[14].toIntOrNull() ?: 0
                if (name.isEmpty() || lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
                CityRecord(name = name, countryCode = country, lat = lat, lon = lon, population = pop)
            }
            // Compact 5-column cached TSV (name \t cc \t lat \t lon \t pop)
            parts.size >= 4 -> {
                val name = parts[0].trim()
                val country = parts[1].trim()
                val lat = parts[2].toDoubleOrNull() ?: return null
                val lon = parts[3].toDoubleOrNull() ?: return null
                val pop = parts.getOrNull(4)?.toIntOrNull() ?: 0
                if (name.isEmpty() || lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
                CityRecord(name = name, countryCode = country, lat = lat, lon = lon, population = pop)
            }
            else -> null
        }
    }

    fun resolveCity(latLon: String?): String? {
        if (latLon.isNullOrBlank()) return null
        val parts = latLon.split(',')
        if (parts.size != 2) return null
        val lat = parts[0].trim().toDoubleOrNull() ?: return null
        val lon = parts[1].trim().toDoubleOrNull() ?: return null
        return resolveCity(lat, lon)
    }

    fun resolveCity(lat: Double, lon: Double, maxRadiusKm: Double = 85.0): String? {
        if (lat == 0.0 && lon == 0.0) return null
        val grid = spatialGrid
        val baseLatCell = floor(lat).toInt().coerceIn(-90, 89)
        val baseLonCell = floor(lon).toInt().coerceIn(-180, 179)

        var nearest: CityRecord? = null
        var bestDist = Double.MAX_VALUE

        // Search 3×3 neighboring 1° grid cells (~111 km latitude band) in O(1) time
        for (dLat in -1..1) {
            val latCell = baseLatCell + dLat
            if (latCell < -90 || latCell > 89) continue
            for (dLon in -1..1) {
                var lonCell = baseLonCell + dLon
                if (lonCell < -180) lonCell += 360
                if (lonCell > 179) lonCell -= 360
                val bucket = grid[cellKey(latCell, lonCell)] ?: continue
                for (city in bucket) {
                    val d = haversineKm(lat, lon, city.lat, city.lon)
                    if (d < bestDist || (d == bestDist && city.population > (nearest?.population ?: -1))) {
                        bestDist = d
                        nearest = city
                    }
                }
            }
        }
        return if (bestDist <= maxRadiusKm) nearest?.displayLabel else null
    }

    private fun buildGrid(records: List<CityRecord>): Map<Int, List<CityRecord>> {
        val map = HashMap<Int, MutableList<CityRecord>>(records.size.coerceAtMost(20_000))
        for (city in records) {
            val latCell = floor(city.lat).toInt().coerceIn(-90, 89)
            val lonCell = floor(city.lon).toInt().coerceIn(-180, 179)
            map.getOrPut(cellKey(latCell, lonCell)) { ArrayList(4) }.add(city)
        }
        return map
    }

    private fun cellKey(latCell: Int, lonCell: Int): Int =
        (latCell + 90) * 360 + (lonCell + 180)

    internal fun haversineKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6371.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2) * sin(dLat / 2) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) *
            sin(dLon / 2) * sin(dLon / 2)
        return 2 * r * atan2(sqrt(a), sqrt(1 - a))
    }
}
