package com.obsidianlens.core.mediaindex.db

import androidx.sqlite.db.SupportSQLiteDatabase
import org.json.JSONObject
import java.util.Locale

/**
 * Offline SQLite **FTS5** full-text search index over filenames, physical folders,
 * camera models, ISO/aperture/shutter telemetry, MIME types, XMP tags, and
 * offline GeoNames city names.
 *
 * Uses `CREATE VIRTUAL TABLE media_fts USING fts5(...)` with automatic fallback
 * to `USING fts4(...)` on rare API 24-28 SQLite builds compiled without FTS5.
 */
object MediaFtsIndex {

    private const val TABLE_NAME = "media_fts"

    @Volatile
    private var usingFts5: Boolean = true

    val activeEngineLabel: String
        get() = if (usingFts5) "FTS5" else "FTS4"

    fun ensureCreated(db: SupportSQLiteDatabase) {
        val existingSql = runCatching {
            db.query("SELECT sql FROM sqlite_master WHERE type='table' AND name='$TABLE_NAME'").use { c ->
                if (c.moveToFirst()) c.getString(0).orEmpty() else null
            }
        }.getOrNull()

        if (!existingSql.isNullOrBlank()) {
            usingFts5 = existingSql.contains("fts5", ignoreCase = true)
            return
        }

        if (supportsFts5(db)) {
            usingFts5 = true
            db.execSQL(
                """
                CREATE VIRTUAL TABLE IF NOT EXISTS $TABLE_NAME USING fts5(
                    media_id UNINDEXED,
                    display_name,
                    folder_path,
                    camera_model,
                    camera_telemetry,
                    mime_type,
                    tags,
                    city_name,
                    tokenize='unicode61'
                )
                """.trimIndent(),
            )
        } else {
            usingFts5 = false
            db.execSQL(
                """
                CREATE VIRTUAL TABLE IF NOT EXISTS $TABLE_NAME USING fts4(
                    media_id,
                    display_name,
                    folder_path,
                    camera_model,
                    camera_telemetry,
                    mime_type,
                    tags,
                    city_name
                )
                """.trimIndent(),
            )
        }
    }

    private fun supportsFts5(db: SupportSQLiteDatabase): Boolean = runCatching {
        db.query("PRAGMA compile_options").use { cursor ->
            while (cursor.moveToNext()) {
                val opt = cursor.getString(0)?.uppercase(Locale.US) ?: continue
                if (opt == "ENABLE_FTS5" || opt.endsWith("_ENABLE_FTS5")) {
                    return@runCatching true
                }
            }
        }
        false
    }.getOrDefault(false)

    fun upsertEntries(db: SupportSQLiteDatabase, entities: List<MediaIndexEntity>) {
        if (entities.isEmpty()) return
        ensureCreated(db)
        db.beginTransaction()
        try {
            for (entity in entities) {
                db.execSQL(
                    "DELETE FROM $TABLE_NAME WHERE media_id = ?",
                    arrayOf(entity.id.toString()),
                )

                val exif = runCatching { JSONObject(entity.exifJson) }.getOrDefault(JSONObject())
                val cameraModel = exif.optString("cam", "")
                val telemetry = buildString {
                    append(exif.optString("f", ""))
                    append(' ')
                    append(exif.optString("ss", ""))
                    append(' ')
                    append(exif.optString("iso", ""))
                    append(' ')
                    append(exif.optString("fl", ""))
                    if (exif.optBoolean("hdr", false)) append(" hdr ultrahdr")
                }.trim()

                val resolvedCity = OfflineGeoNamesIndex.resolveCity(entity.latLon)
                    ?: exif.optString("loc", "")
                val folderCombined = "${entity.bucketName} ${entity.relativePath}".trim()
                val normalizedTags = entity.tags.replace(',', ' ')

                db.execSQL(
                    """
                    INSERT INTO $TABLE_NAME(
                        media_id,
                        display_name,
                        folder_path,
                        camera_model,
                        camera_telemetry,
                        mime_type,
                        tags,
                        city_name
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                    """.trimIndent(),
                    arrayOf(
                        entity.id.toString(),
                        entity.displayName,
                        folderCombined,
                        cameraModel,
                        telemetry,
                        entity.mimeType,
                        normalizedTags,
                        resolvedCity,
                    ),
                )
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun deleteByIds(db: SupportSQLiteDatabase, ids: List<Long>) {
        if (ids.isEmpty()) return
        ensureCreated(db)
        db.beginTransaction()
        try {
            for (id in ids) {
                db.execSQL("DELETE FROM $TABLE_NAME WHERE media_id = ?", arrayOf(id.toString()))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun rebuildAll(db: SupportSQLiteDatabase, entities: List<MediaIndexEntity>) {
        ensureCreated(db)
        db.beginTransaction()
        try {
            db.execSQL("DELETE FROM $TABLE_NAME")
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        upsertEntries(db, entities)
    }

    /**
     * Executes an instant offline SQLite FTS5 (or FTS4 fallback) prefix search across all
     * indexed columns and returns matching `media_index.id` values ordered by relevance.
     */
    fun searchIds(
        db: SupportSQLiteDatabase,
        rawQuery: String,
        limit: Int = 250,
    ): List<Long> {
        ensureCreated(db)
        val safeLimit = limit.coerceIn(1, 500)
        val ftsExpression = buildSafeMatchExpression(rawQuery, fts5 = usingFts5) ?: return emptyList()

        val sql = if (usingFts5) {
            "SELECT media_id FROM $TABLE_NAME WHERE $TABLE_NAME MATCH ? ORDER BY bm25($TABLE_NAME) LIMIT $safeLimit"
        } else {
            "SELECT media_id FROM $TABLE_NAME WHERE $TABLE_NAME MATCH ? LIMIT $safeLimit"
        }

        val ids = ArrayList<Long>()
        runCatching {
            db.query(sql, arrayOf(ftsExpression)).use { cursor ->
                while (cursor.moveToNext()) {
                    cursor.getString(0)?.toLongOrNull()?.let { ids.add(it) }
                }
            }
        }
        return ids
    }

    internal fun buildSafeMatchExpression(rawQuery: String, fts5: Boolean = true): String? {
        val tokens = rawQuery
            .lowercase(Locale.US)
            .split(Regex("""[\s,;/._-]+"""))
            .map { token -> token.replace(Regex("""[^a-z0-9]"""), "").trim() }
            .filter { it.isNotEmpty() && it !in reservedOperators }

        if (tokens.isEmpty()) return null
        return if (fts5) {
            tokens.joinToString(separator = " AND ") { token -> "\"$token\"*" }
        } else {
            tokens.joinToString(separator = " ") { token -> "$token*" }
        }
    }

    private val reservedOperators = setOf("and", "or", "not", "near")
}
