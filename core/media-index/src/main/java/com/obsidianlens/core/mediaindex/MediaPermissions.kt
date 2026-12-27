package com.obsidianlens.core.mediaindex

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

enum class MediaAccessLevel {
    FULL,
    PARTIAL,
    DENIED,
}

data class MediaPermissionState(
    val accessLevel: MediaAccessLevel = MediaAccessLevel.DENIED,
    val hasMediaLocation: Boolean = false,
) {
    val canReadMedia: Boolean
        get() = accessLevel == MediaAccessLevel.FULL || accessLevel == MediaAccessLevel.PARTIAL
}

/**
 * Single runtime permission request builder & evaluator supporting
 * Android 14+ Partial Photo Access (READ_MEDIA_VISUAL_USER_SELECTED),
 * Android 13 granular media, ACCESS_MEDIA_LOCATION, and legacy API 24-32 fallback.
 */
object MediaPermissions {

    fun requiredRuntimePermissions(sdkInt: Int = Build.VERSION.SDK_INT): Array<String> = when {
        sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> arrayOf(
            Manifest.permission.READ_MEDIA_IMAGES,
            Manifest.permission.READ_MEDIA_VIDEO,
            Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
            Manifest.permission.ACCESS_MEDIA_LOCATION,
        )
        sdkInt >= Build.VERSION_CODES.TIRAMISU -> arrayOf(
            Manifest.permission.READ_MEDIA_IMAGES,
            Manifest.permission.READ_MEDIA_VIDEO,
            Manifest.permission.ACCESS_MEDIA_LOCATION,
        )
        sdkInt >= Build.VERSION_CODES.Q -> arrayOf(
            Manifest.permission.READ_EXTERNAL_STORAGE,
            Manifest.permission.ACCESS_MEDIA_LOCATION,
        )
        else -> arrayOf(
            Manifest.permission.READ_EXTERNAL_STORAGE,
        )
    }

    fun evaluate(context: Context, sdkInt: Int = Build.VERSION.SDK_INT): MediaPermissionState {
        fun isGranted(permission: String): Boolean =
            ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

        val hasLocation = if (sdkInt >= Build.VERSION_CODES.Q) {
            isGranted(Manifest.permission.ACCESS_MEDIA_LOCATION)
        } else {
            true
        }

        val accessLevel = when {
            sdkInt >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> {
                val fullImages = isGranted(Manifest.permission.READ_MEDIA_IMAGES)
                val fullVideo = isGranted(Manifest.permission.READ_MEDIA_VIDEO)
                val partialSelected = isGranted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
                when {
                    fullImages && fullVideo -> MediaAccessLevel.FULL
                    partialSelected || fullImages || fullVideo -> MediaAccessLevel.PARTIAL
                    else -> MediaAccessLevel.DENIED
                }
            }
            sdkInt >= Build.VERSION_CODES.TIRAMISU -> {
                val images = isGranted(Manifest.permission.READ_MEDIA_IMAGES)
                val video = isGranted(Manifest.permission.READ_MEDIA_VIDEO)
                if (images || video) MediaAccessLevel.FULL else MediaAccessLevel.DENIED
            }
            else -> {
                if (isGranted(Manifest.permission.READ_EXTERNAL_STORAGE)) {
                    MediaAccessLevel.FULL
                } else {
                    MediaAccessLevel.DENIED
                }
            }
        }

        return MediaPermissionState(
            accessLevel = accessLevel,
            hasMediaLocation = hasLocation,
        )
    }
}
