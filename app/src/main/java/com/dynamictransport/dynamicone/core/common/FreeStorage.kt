package com.dynamictransport.dynamicone.core.common

import android.content.Context
import android.os.Build
import android.os.storage.StorageManager
import java.io.File
import java.io.IOException

/**
 * What the system can give the app in [directory]: from Android 8 on that counts cached data it may clear, like the
 * system does when the file is written. Before Android 8 it is the free space.
 */
@Throws(IOException::class)
fun Context.allocatableBytes(directory: File): Long {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return directory.usableSpace
    val storage = getSystemService(StorageManager::class.java)
    return storage.getAllocatableBytes(storage.getUuidForPath(directory))
}
