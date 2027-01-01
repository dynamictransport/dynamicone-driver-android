package com.dynamictransport.dynamicone.core.mdm

import android.app.WallpaperManager
import android.content.Context
import android.graphics.BitmapFactory
import android.os.Build
import com.dynamictransport.dynamicone.core.common.AppDirectories
import com.dynamictransport.dynamicone.core.common.AppLogger
import com.dynamictransport.dynamicone.core.common.IoDispatcher
import com.dynamictransport.dynamicone.core.network.RemoteException
import com.dynamictransport.dynamicone.domain.model.DeviceWallpaper
import com.dynamictransport.dynamicone.domain.repository.DeviceManagementGateway
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/** docs/29 §6.3: the wallpaper is decoded no larger than twice the screen's longest side. */
object WallpaperSampling {
    /** The smallest power of two (what the decoder takes) that brings the image's longest side under the limit. */
    fun sampleSize(width: Int, height: Int, screenLongestSide: Int): Int {
        val limit = screenLongestSide.coerceAtLeast(1).toLong() * 2
        val longest = maxOf(width, height).toLong()
        var sample = 1
        // The decoder may round a side up: the check does the same.
        while ((longest + sample - 1) / sample > limit && sample < MAX_SAMPLE) sample *= 2
        return sample
    }

    private const val MAX_SAMPLE = 1 shl 16
}

/** `WallpaperManager` behind an interface. */
fun interface DeviceWallpaperSetter {
    /** Puts [image] (JPEG or PNG) on the home and the lock screen. @return false when the phone did not take it. */
    fun set(image: File): Boolean
}

@Singleton
class AndroidDeviceWallpaperSetter @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val logger: AppLogger,
) : DeviceWallpaperSetter {

    override fun set(image: File): Boolean = try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(image.path, bounds)
        val metrics = context.resources.displayMetrics
        val options = BitmapFactory.Options().apply {
            inSampleSize = WallpaperSampling.sampleSize(bounds.outWidth, bounds.outHeight, maxOf(metrics.widthPixels, metrics.heightPixels))
        }
        val bitmap = if (bounds.outWidth > 0 && bounds.outHeight > 0) BitmapFactory.decodeFile(image.path, options) else null
        if (bitmap == null) {
            false
        } else {
            try {
                val wallpapers = WallpaperManager.getInstance(context)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    // 0 is the system's "not set".
                    wallpapers.setBitmap(bitmap, null, true, WallpaperManager.FLAG_SYSTEM or WallpaperManager.FLAG_LOCK) != 0
                } else {
                    // Android 6 has one wallpaper for the home and the lock screen.
                    wallpapers.setBitmap(bitmap)
                    true
                }
            } finally {
                bitmap.recycle()
            }
        }
    } catch (e: IOException) {
        logger.warn("device wallpaper", e)
        false
    } catch (e: RuntimeException) {
        logger.warn("device wallpaper", e)
        false
    } catch (e: OutOfMemoryError) {
        // An image too large for this phone must not take the check-in down with it.
        logger.warn("device wallpaper", e)
        false
    }
}

/**
 * The company wallpaper (docs/29 §6.3): downloaded and checked once per id, then put on both screens. A failure
 * leaves everything as it was and is tried again at the next check-in.
 */
@Singleton
class DeviceWallpaperSync @Inject constructor(
    private val gateway: DeviceManagementGateway,
    private val setter: DeviceWallpaperSetter,
    private val controller: DevicePolicyController,
    private val state: DeviceManagementStateStore,
    private val directories: AppDirectories,
    private val logger: AppLogger,
    @param:IoDispatcher private val io: CoroutineDispatcher,
) {
    /**
     * [wallpaper] null leaves the wallpaper alone. The driver is kept from changing it ([blockChange]) only while
     * a company wallpaper is on the phone, or when the office sends none at all. A phone that is not device owner
     * gets the wallpaper too; there the driver can change it, and it comes back only with a new one from the office.
     */
    suspend fun sync(wallpaper: DeviceWallpaper?, blockChange: Boolean) {
        if (!blockChange) restrict(false)
        if (wallpaper != null && wallpaper.id != state.wallpaperIdApplied() && apply(wallpaper)) {
            state.setWallpaperIdApplied(wallpaper.id)
            logger.event("device_wallpaper_applied")
        }
        if (blockChange && (wallpaper == null || state.wallpaperIdApplied() != null)) restrict(true)
    }

    private suspend fun apply(wallpaper: DeviceWallpaper): Boolean = withContext(io) {
        val file = File(directories.cacheDir, DOWNLOAD_FILE_NAME)
        try {
            file.delete()
            try {
                // One byte more than announced is enough to see that the file is not the announced one.
                gateway.downloadWallpaper(wallpaper.id, file, maxBytes = wallpaper.sizeBytes + 1)
            } catch (e: RemoteException) {
                logger.warn("device wallpaper download", e)
                return@withContext false
            } catch (e: IOException) {
                logger.warn("device wallpaper download", e)
                return@withContext false
            }
            if (file.length() != wallpaper.sizeBytes || sha256Hex(file) != wallpaper.sha256) {
                logger.warn("device wallpaper checksum")
                return@withContext false
            }
            // On some Android versions the restriction stops the app's own call too: it is lifted for the moment.
            restrict(false)
            try {
                setter.set(file)
            } catch (e: RuntimeException) {
                logger.warn("device wallpaper", e)
                false
            }
        } finally {
            file.delete()
        }
    }

    private fun restrict(blocked: Boolean) {
        // Only a device owner can set the restriction; without the role there is none to lift either.
        if (!controller.isDeviceOwner) return
        try {
            controller.setRestriction(DeviceRestriction.SET_WALLPAPER, blocked)
        } catch (e: RuntimeException) {
            // SecurityException (role lost meanwhile) or a vendor's refusal: reported, never fatal.
            logger.warn("device policy ${DeviceRestriction.SET_WALLPAPER.name}", e)
        }
    }

    companion object {
        const val DOWNLOAD_FILE_NAME = "mdm-wallpaper"
    }
}
