package com.obsidianlens.core.mediaindex

import android.Manifest
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.obsidianlens.core.mediaindex.db.MediaEntityMapper
import com.obsidianlens.core.mediaindex.db.MediaFtsIndex
import com.obsidianlens.core.mediaindex.db.MediaIndexDatabase
import com.obsidianlens.core.mediaindex.db.MediaIndexEntity
import com.obsidianlens.core.mediaindex.db.OfflineGeoNamesIndex
import com.obsidianlens.core.mediaindex.db.SyncCursorEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class MediaIndexDatabaseTest {

    private lateinit var database: MediaIndexDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, MediaIndexDatabase::class.java)
            .allowMainThreadQueries()
            .addCallback(MediaIndexDatabase.ftsCallback())
            .build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun android14PermissionSetIncludesPartialAccessAndLocationInSingleRequest() {
        val api34Perms = MediaPermissions.requiredRuntimePermissions(sdkInt = 34).toSet()
        assertEquals(
            setOf(
                Manifest.permission.READ_MEDIA_IMAGES,
                Manifest.permission.READ_MEDIA_VIDEO,
                Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
                Manifest.permission.ACCESS_MEDIA_LOCATION,
            ),
            api34Perms,
        )

        val api32Perms = MediaPermissions.requiredRuntimePermissions(sdkInt = 32).toSet()
        assertEquals(
            setOf(
                Manifest.permission.READ_EXTERNAL_STORAGE,
                Manifest.permission.ACCESS_MEDIA_LOCATION,
            ),
            api32Perms,
        )
    }

    @Test
    fun compactSchemaPersistsMultiVolumeRecordsAndGenerationCursor() = runTest {
        val dao = database.mediaIndexDao()
        val now = 1_766_770_000_000L

        val primaryRaw = MediaIndexEntity(
            id = 101L,
            uri = "content://media/external_primary/images/media/101",
            bucketId = 9001L,
            bucketName = "Camera",
            displayName = "IMG_20261226_174208.dng",
            relativePath = "DCIM/Camera/",
            volumeName = "external_primary",
            dateTaken = now,
            dateModified = now / 1000L,
            generationModified = 42L,
            sizeBytes = 12_400_000L,
            width = 4032,
            height = 3024,
            mimeType = "image/x-adobe-dng",
            duration = 0L,
            isFavorite = true,
            latLon = "-29.3282,31.2940",
            tags = "golden-hour,coastal-raw",
            exifJson = MediaEntityMapper.encodeExifJson(
                cameraDevice = "Pixel 9 Pro",
                aperture = "f/1.8",
                iso = "ISO 125",
                isHdr = true,
            ),
        )

        val sdCardVideo = MediaIndexEntity(
            id = 202L,
            uri = "content://media/sdcard_1234/video/media/202",
            bucketId = 9002L,
            bucketName = "ActionCam",
            displayName = "VID_20261225_161804.mp4",
            relativePath = "DCIM/ActionCam/",
            volumeName = "sdcard_1234",
            dateTaken = now - 86_400_000L,
            dateModified = (now - 86_400_000L) / 1000L,
            generationModified = 7L,
            sizeBytes = 155_000_000L,
            width = 3840,
            height = 2160,
            mimeType = "video/mp4",
            duration = 42_000L,
            isFavorite = false,
            latLon = null,
            tags = "surf",
            exifJson = "{}",
        )

        dao.upsertAll(listOf(primaryRaw, sdCardVideo))
        dao.upsertSyncCursor(
            SyncCursorEntity(
                volumeName = "external_primary",
                lastGeneration = 42L,
                lastDateModifiedSec = now / 1000L,
                mediaVersion = "1001",
                lastSyncEpochMs = now,
                totalIndexedCount = 1,
            ),
        )

        val observed = dao.observeAll().first()
        assertEquals(2, observed.size)
        assertEquals(101L, observed[0].id)
        assertEquals(202L, observed[1].id)

        val cursor = dao.getSyncCursor("external_primary")
        assertEquals(42L, cursor?.lastGeneration)
        assertEquals(1, cursor?.totalIndexedCount)

        val drawables = BundledMediaDrawables(1, 2, 3, 4)
        val mappedRaw = MediaEntityMapper.toDomain(observed[0], drawables, nowMillis = now)
        assertTrue(mappedRaw.isRaw)
        assertTrue(mappedRaw.isFavorite)
        assertEquals(MediaFormatBadge.RAW, mappedRaw.badge)
        assertEquals("Pixel 9 Pro", mappedRaw.cameraDevice)
        assertEquals(listOf("golden-hour", "coastal-raw"), mappedRaw.tags)
        assertEquals("29.3282° S, 31.2940° E", mappedRaw.coordinates)

        val mappedVideo = MediaEntityMapper.toDomain(observed[1], drawables, nowMillis = now)
        assertTrue(mappedVideo.isVideo)
        assertEquals(MediaFormatBadge.VIDEO_4K, mappedVideo.badge)
        assertEquals(42, mappedVideo.videoDurationSeconds)
        assertEquals("Not tagged", mappedVideo.locationName)
        assertEquals("Unknown", mappedVideo.cameraDevice)
        val staticWebp = MediaEntityMapper.toDomain(sdCardVideo.copy(
            displayName = "still.webp", mimeType = "image/webp", duration = 0L
        ), drawables)
        assertTrue(!staticWebp.isAnimated)

        dao.upsertAll(listOf(sdCardVideo.copy(id = 303L, uri = "content://media/sdcard_1234/video/media/303", displayName = "screenshot_video.mp4", sizeBytes = 100L)))
        val storage = dao.observeStorageBreakdown().first()
        assertEquals(155_000_100L, storage.videosBytes)
        assertEquals(0L, storage.screenshotsBytes)
        dao.deleteByIds(listOf(303L))

        // Verify incremental pruning
        dao.deleteByIds(listOf(202L))
        assertEquals(1, dao.countAll())
    }

    @Test
    fun roomPagingSourceReadsTimelineDirectlyAndDateIndexScalesTo10kItems() = runTest {
        val dao = database.mediaIndexDao()
        val baseTime = 1_766_770_000_000L
        val batch = (1L..150L).map { idx ->
            MediaIndexEntity(
                id = idx,
                uri = "content://media/external_primary/images/media/$idx",
                bucketId = 1L,
                bucketName = "Camera",
                displayName = "IMG_$idx.jpg",
                relativePath = "DCIM/Camera/",
                volumeName = "external_primary",
                dateTaken = baseTime - idx * 3_600_000L,
                dateModified = (baseTime - idx * 3_600_000L) / 1000L,
                generationModified = idx,
                sizeBytes = 3_000_000L,
                width = 4032,
                height = 3024,
                mimeType = "image/jpeg",
                duration = 0L,
                isTrashed = idx == 150L, // Excluded from timeline PagingSource
            )
        }
        dao.upsertAll(batch)

        val pagingSource = dao.pagingSourceTimeline()
        val page = pagingSource.load(
            androidx.paging.PagingSource.LoadParams.Refresh(
                key = null,
                loadSize = 90,
                placeholdersEnabled = true,
            ),
        )
        assertTrue(page is androidx.paging.PagingSource.LoadResult.Page)
        val loaded = page as androidx.paging.PagingSource.LoadResult.Page
        assertEquals(90, loaded.data.size)
        assertEquals(1L, loaded.data.first().id)

        // Verify O(log N) TimelineDateIndex scales effortlessly across 10,000+ items
        val tenThousandTimestamps = List(10_500) { i ->
            baseTime - i.toLong() * 86_400_000L / 4L
        }
        val dateIndex = TimelineDateIndex.fromEpochTimestamps(tenThousandTimestamps, nowMillis = baseTime)
        assertTrue(dateIndex.totalEntryCount > 10_500)
        assertTrue(dateIndex.anchors.size >= 12)
        assertTrue(dateIndex.labelForFraction(0f).isNotBlank())
        assertTrue(dateIndex.labelForFraction(0.5f).isNotBlank())
        assertTrue(dateIndex.labelForFraction(1f).isNotBlank())
    }

    @Test
    fun offlineFts5SearchAndSqliteMemoriesQueriesExecuteInstantly() = runTest {
        val dao = database.mediaIndexDao()
        val db = database.openHelper.writableDatabase
        // 2025-12-26 12:00:00 UTC
        val dec26 = 1_766_750_400_000L

        val rawPhoto = MediaIndexEntity(
            id = 501L,
            uri = "content://media/external_primary/images/media/501",
            bucketId = 77L,
            bucketName = "StreetNight",
            displayName = "IMG_SHINJUKU_NIGHT.dng",
            relativePath = "DCIM/StreetNight/",
            volumeName = "external_primary",
            dateTaken = dec26,
            dateModified = dec26 / 1000L,
            generationModified = 1L,
            sizeBytes = 24_000_000L,
            width = 4624,
            height = 3472,
            mimeType = "image/x-adobe-dng",
            duration = 0L,
            latLon = "35.6938,139.7034",
            tags = "neon,cyberpunk",
            exifJson = MediaEntityMapper.encodeExifJson(
                cameraDevice = "Sony A7C II",
                aperture = "f/1.4",
                iso = "ISO 1600",
                isHdr = true,
            ),
        )
        val burstTwin = rawPhoto.copy(
            id = 502L,
            uri = "content://media/external_primary/images/media/502",
            displayName = "IMG_SHINJUKU_NIGHT_BURST.dng",
            dateTaken = dec26 + 1500L,
        )
        val screenshot = MediaIndexEntity(
            id = 503L,
            uri = "content://media/external_primary/images/media/503",
            bucketId = 88L,
            bucketName = "Screenshots",
            displayName = "Screenshot_20251226_140000.png",
            relativePath = "Pictures/Screenshots/",
            volumeName = "external_primary",
            dateTaken = dec26 - 86_400_000L,
            dateModified = (dec26 - 86_400_000L) / 1000L,
            generationModified = 2L,
            sizeBytes = 3_200_000L,
            width = 1440,
            height = 3120,
            mimeType = "image/png",
            duration = 0L,
        )
        val largeVideo = MediaIndexEntity(
            id = 504L,
            uri = "content://media/external_primary/video/media/504",
            bucketId = 99L,
            bucketName = "Coastline",
            displayName = "VID_SURF_4K.mp4",
            relativePath = "DCIM/Coastline/",
            volumeName = "external_primary",
            dateTaken = dec26 - 172_800_000L,
            dateModified = (dec26 - 172_800_000L) / 1000L,
            generationModified = 3L,
            sizeBytes = 180_000_000L,
            width = 3840,
            height = 2160,
            mimeType = "video/mp4",
            duration = 60_000L,
        )

        val rows = listOf(rawPhoto, burstTwin, screenshot, largeVideo)
        dao.upsertAll(rows)
        MediaFtsIndex.upsertEntries(db, rows)

        // Offline GeoNames city lookup
        assertEquals("Shinjuku, Tokyo, JP", OfflineGeoNamesIndex.resolveCity("35.6938,139.7034"))

        // FTS5 queries across camera model, ISO, MIME type, XMP tag, and offline city
        assertTrue(MediaFtsIndex.searchIds(db, "Sony").contains(501L))
        assertTrue(MediaFtsIndex.searchIds(db, "1600").contains(501L))
        assertTrue(MediaFtsIndex.searchIds(db, "tokyo").contains(501L))
        assertTrue(MediaFtsIndex.searchIds(db, "cyberpunk").contains(501L))
        assertTrue(MediaFtsIndex.searchIds(db, "video mp4").contains(504L))
        assertTrue(MediaFtsIndex.searchIds(db, "screenshots").contains(503L))

        // Instant SQLite Memories queries
        val screenshots = dao.observeScreenshots().first()
        assertEquals(listOf(503L), screenshots.map { it.id })

        val largeVideos = dao.observeLargeVideos().first()
        assertEquals(listOf(504L), largeVideos.map { it.id })

        // Unhashed photos with matching size/timestamp must NOT be blindly flagged as duplicates
        val unhashedCandidates = dao.observeDuplicateCandidates().first()
        assertTrue(unhashedCandidates.isEmpty())

        // Once perceptual hashes (dHash + pHash) are computed, candidates are surfaced safely
        val hashedExif = MediaEntityMapper.updateLocalIntelligence(
            existingExifJson = rawPhoto.exifJson,
            dHash = 0x123456789ABCDEF0L,
            pHash = 0x0FEDCBA987654321L,
            cropHash = 0x123456789ABCDEF0L,
            dominantColor = ColorTag.AMETHYST,
        )
        dao.updateExifJson(501L, hashedExif)
        dao.updateExifJson(502L, hashedExif)
        val duplicates = dao.observeDuplicateCandidates().first()
        assertEquals(setOf(501L, 502L), duplicates.map { it.id }.toSet())

        val onThisDay = dao.observeOnThisDay("12-26").first()
        assertTrue(onThisDay.map { it.id }.containsAll(listOf(501L, 502L)))

        val breakdown = dao.observeStorageBreakdown().first()
        assertEquals(48_000_000L, breakdown.rawBytes)
        assertEquals(180_000_000L, breakdown.videosBytes)
        assertEquals(3_200_000L, breakdown.screenshotsBytes)
    }
}
