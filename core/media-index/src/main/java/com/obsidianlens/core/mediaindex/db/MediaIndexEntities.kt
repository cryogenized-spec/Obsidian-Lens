package com.obsidianlens.core.mediaindex.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Compact Room entity caching local MediaStore records across VOLUME_EXTERNAL
 * (internal primary storage + removable SD cards) in SQLite WAL mode.
 */
@Entity(
    tableName = "media_index",
    indices = [
        Index(value = ["date_taken"]),
        Index(value = ["bucket_id"]),
        Index(value = ["volume_name"]),
        Index(value = ["generation_modified"]),
        Index(value = ["is_favorite"]),
        Index(value = ["is_trashed"]),
        Index(value = ["is_in_vault"]),
    ],
)
data class MediaIndexEntity(
    @PrimaryKey
    @ColumnInfo(name = "id")
    val id: Long,
    @ColumnInfo(name = "uri")
    val uri: String,
    @ColumnInfo(name = "bucket_id")
    val bucketId: Long,
    @ColumnInfo(name = "bucket_name")
    val bucketName: String,
    @ColumnInfo(name = "display_name")
    val displayName: String,
    @ColumnInfo(name = "relative_path")
    val relativePath: String,
    @ColumnInfo(name = "volume_name")
    val volumeName: String,
    @ColumnInfo(name = "date_taken")
    val dateTaken: Long,
    @ColumnInfo(name = "date_modified")
    val dateModified: Long,
    @ColumnInfo(name = "generation_modified")
    val generationModified: Long,
    @ColumnInfo(name = "size_bytes")
    val sizeBytes: Long,
    @ColumnInfo(name = "width")
    val width: Int,
    @ColumnInfo(name = "height")
    val height: Int,
    @ColumnInfo(name = "mime_type")
    val mimeType: String,
    @ColumnInfo(name = "duration")
    val duration: Long,
    @ColumnInfo(name = "is_favorite")
    val isFavorite: Boolean = false,
    @ColumnInfo(name = "is_trashed")
    val isTrashed: Boolean = false,
    @ColumnInfo(name = "is_in_vault")
    val isInVault: Boolean = false,
    @ColumnInfo(name = "lat_lon")
    val latLon: String? = null,
    @ColumnInfo(name = "tags")
    val tags: String = "",
    @ColumnInfo(name = "exif_json")
    val exifJson: String = "{}",
)

/**
 * Per-volume incremental sync watermark persisting MediaStore.getGeneration()
 * (API 30+) and DATE_MODIFIED cursor fallback (API 24-29).
 */
@Entity(tableName = "sync_cursor")
data class SyncCursorEntity(
    @PrimaryKey
    @ColumnInfo(name = "volume_name")
    val volumeName: String,
    @ColumnInfo(name = "last_generation")
    val lastGeneration: Long,
    @ColumnInfo(name = "last_date_modified_sec")
    val lastDateModifiedSec: Long,
    @ColumnInfo(name = "media_version")
    val mediaVersion: String,
    @ColumnInfo(name = "last_sync_epoch_ms")
    val lastSyncEpochMs: Long,
    @ColumnInfo(name = "total_indexed_count")
    val totalIndexedCount: Int,
)
