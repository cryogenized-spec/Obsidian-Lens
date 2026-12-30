package com.obsidianlens.core.mediaindex.db

import androidx.paging.PagingSource
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

data class StorageBreakdownRow(
    @ColumnInfo(name = "photos_bytes") val photosBytes: Long = 0L,
    @ColumnInfo(name = "videos_bytes") val videosBytes: Long = 0L,
    @ColumnInfo(name = "raw_bytes") val rawBytes: Long = 0L,
    @ColumnInfo(name = "screenshots_bytes") val screenshotsBytes: Long = 0L,
)

@Dao
interface MediaIndexDao {

    @Query("SELECT * FROM media_index ORDER BY date_taken DESC, id DESC")
    fun observeAll(): Flow<List<MediaIndexEntity>>

    @Query("SELECT * FROM media_index ORDER BY date_taken DESC, id DESC")
    suspend fun getAllSnapshot(): List<MediaIndexEntity>

    @Query(
        "SELECT * FROM media_index WHERE is_trashed = 0 AND is_in_vault = 0 AND uri NOT LIKE 'obsidian-vault://%' ORDER BY date_taken DESC, id DESC",
    )
    fun pagingSourceTimeline(): PagingSource<Int, MediaIndexEntity>

    @Query("SELECT COUNT(*) FROM media_index WHERE is_trashed = 0 AND is_in_vault = 0 AND uri NOT LIKE 'obsidian-vault://%'")
    fun observeTimelineCount(): Flow<Int>

    @Query(
        "SELECT date_taken FROM media_index WHERE is_trashed = 0 AND is_in_vault = 0 AND uri NOT LIKE 'obsidian-vault://%' ORDER BY date_taken DESC, id DESC",
    )
    fun observeTimelineTimestamps(): Flow<List<Long>>

    // --- Instant Local SQLite "Memories" & Cleanup Queries ---

    @Query(
        """
        SELECT * FROM media_index
        WHERE is_trashed = 0 AND is_in_vault = 0 AND uri NOT LIKE 'obsidian-vault://%'
          AND strftime('%m-%d', date_taken / 1000, 'unixepoch', 'localtime') = :monthDay
        ORDER BY date_taken DESC, id DESC
        """,
    )
    fun observeOnThisDay(monthDay: String): Flow<List<MediaIndexEntity>>

    @Query(
        """
        SELECT * FROM media_index
        WHERE is_trashed = 0 AND is_in_vault = 0 AND uri NOT LIKE 'obsidian-vault://%'
          AND (LOWER(relative_path) LIKE '%screenshot%' OR LOWER(display_name) LIKE '%screenshot%')
        ORDER BY date_taken DESC, id DESC
        """,
    )
    fun observeScreenshots(): Flow<List<MediaIndexEntity>>

    @Query(
        """
        SELECT * FROM media_index
        WHERE is_trashed = 0 AND is_in_vault = 0 AND uri NOT LIKE 'obsidian-vault://%'
          AND LOWER(mime_type) LIKE 'video/%'
          AND size_bytes >= :minBytes
        ORDER BY size_bytes DESC, date_taken DESC
        """,
    )
    fun observeLargeVideos(minBytes: Long = 104_857_600L): Flow<List<MediaIndexEntity>>

    @Query(
        """
        SELECT m.* FROM media_index m
        WHERE m.is_trashed = 0 AND m.is_in_vault = 0 AND m.uri NOT LIKE 'obsidian-vault://%'
          AND m.exif_json LIKE '%"dhash"%'
          AND m.exif_json LIKE '%"phash"%'
          AND EXISTS (
              SELECT 1 FROM media_index other
              WHERE other.id != m.id
                AND other.is_trashed = 0 AND other.is_in_vault = 0 AND other.uri NOT LIKE 'obsidian-vault://%'
                AND other.exif_json LIKE '%"dhash"%'
                AND other.exif_json LIKE '%"phash"%'
          )
        ORDER BY m.date_taken DESC, m.id DESC
        """,
    )
    fun observeDuplicateCandidates(): Flow<List<MediaIndexEntity>>

    @Query(
        """
        SELECT
            COALESCE(SUM(CASE
                WHEN LOWER(mime_type) LIKE 'video/%' THEN 0
                WHEN LOWER(relative_path) LIKE '%screenshot%' OR LOWER(display_name) LIKE '%screenshot%' THEN 0
                WHEN LOWER(mime_type) LIKE '%dng%' OR LOWER(mime_type) LIKE '%raw%'
                  OR LOWER(display_name) LIKE '%.dng' OR LOWER(display_name) LIKE '%.arw'
                  OR LOWER(display_name) LIKE '%.cr2' OR LOWER(display_name) LIKE '%.nef' THEN 0
                ELSE size_bytes END), 0) AS photos_bytes,
            COALESCE(SUM(CASE
                WHEN LOWER(mime_type) LIKE 'video/%' THEN size_bytes ELSE 0 END), 0) AS videos_bytes,
            COALESCE(SUM(CASE
                WHEN LOWER(mime_type) LIKE 'video/%' THEN 0
                WHEN LOWER(relative_path) LIKE '%screenshot%' OR LOWER(display_name) LIKE '%screenshot%' THEN 0
                WHEN LOWER(mime_type) LIKE '%dng%' OR LOWER(mime_type) LIKE '%raw%'
                  OR LOWER(display_name) LIKE '%.dng' OR LOWER(display_name) LIKE '%.arw'
                  OR LOWER(display_name) LIKE '%.cr2' OR LOWER(display_name) LIKE '%.nef'
                THEN size_bytes ELSE 0 END), 0) AS raw_bytes,
            COALESCE(SUM(CASE
                WHEN LOWER(mime_type) LIKE 'video/%' THEN 0
                WHEN LOWER(relative_path) LIKE '%screenshot%' OR LOWER(display_name) LIKE '%screenshot%'
                THEN size_bytes ELSE 0 END), 0) AS screenshots_bytes
        FROM media_index
        WHERE is_trashed = 0
        """,
    )
    fun observeStorageBreakdown(): Flow<StorageBreakdownRow>

    @Query("SELECT * FROM sync_cursor ORDER BY volume_name ASC")
    fun observeSyncCursors(): Flow<List<SyncCursorEntity>>

    @Query("SELECT * FROM sync_cursor WHERE volume_name = :volumeName LIMIT 1")
    suspend fun getSyncCursor(volumeName: String): SyncCursorEntity?

    @Query("SELECT * FROM sync_cursor")
    suspend fun getAllSyncCursors(): List<SyncCursorEntity>

    @Query("SELECT id FROM media_index WHERE volume_name = :volumeName AND is_in_vault = 0 AND uri NOT LIKE 'obsidian-vault://%'")
    suspend fun getIdsForVolume(volumeName: String): List<Long>

    @Query("SELECT * FROM media_index WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): MediaIndexEntity?

    @Query("SELECT * FROM media_index WHERE id IN (:ids)")
    suspend fun getByIds(ids: List<Long>): List<MediaIndexEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(items: List<MediaIndexEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(item: MediaIndexEntity)

    @Query("DELETE FROM media_index WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: List<Long>)

    @Query("DELETE FROM media_index WHERE volume_name = :volumeName AND is_in_vault = 0 AND uri NOT LIKE 'obsidian-vault://%'")
    suspend fun deleteVolumeRows(volumeName: String)

    @Query("DELETE FROM sync_cursor WHERE volume_name = :volumeName")
    suspend fun deleteSyncCursor(volumeName: String)

    @Query("UPDATE media_index SET is_in_vault = 1, is_trashed = 0 WHERE uri LIKE 'obsidian-vault://%' AND (is_in_vault = 0 OR is_trashed = 1)")
    suspend fun repairEncryptedVaultFlags()

    @Query("UPDATE media_index SET is_favorite = :isFavorite WHERE id = :id")
    suspend fun updateFavorite(id: Long, isFavorite: Boolean)

    @Query("UPDATE media_index SET is_trashed = :isTrashed WHERE id = :id")
    suspend fun updateTrashed(id: Long, isTrashed: Boolean)

    @Query("UPDATE media_index SET is_in_vault = :isInVault WHERE id = :id")
    suspend fun updateInVault(id: Long, isInVault: Boolean)

    @Query("UPDATE media_index SET uri = :uri, is_in_vault = :isInVault, is_trashed = 0 WHERE id = :id")
    suspend fun updateUriAndInVault(id: Long, uri: String, isInVault: Boolean): Int

    @Query("UPDATE media_index SET tags = :tags WHERE id = :id")
    suspend fun updateTags(id: Long, tags: String)

    @Query("UPDATE media_index SET exif_json = :exifJson WHERE id = :id")
    suspend fun updateExifJson(id: Long, exifJson: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSyncCursor(cursor: SyncCursorEntity)

    @Query("SELECT COUNT(*) FROM media_index WHERE volume_name = :volumeName")
    suspend fun countForVolume(volumeName: String): Int

    @Query("SELECT COUNT(*) FROM media_index")
    suspend fun countAll(): Int
}
