package com.neatcode.tabgreater.ui.chart

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.core.content.FileProvider
import androidx.core.graphics.createBitmap
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.util.UUID

/** Exercise real content providers. Only this test's own unique images are written or deleted. */
class ChartSaveTest {
    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val resolver: ContentResolver get() = context.contentResolver
    private val sharedDir: File get() = File(context.cacheDir, ChartShare.DIR).apply { mkdirs() }
    private val name = "chart-test-${UUID.randomUUID()}.png"

    private fun writePng(file: File) {
        val image = createBitmap(31, 47)
        try {
            image.eraseColor(android.graphics.Color.GREEN)
            file.outputStream().use { assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
            image.recycle()
        }
    }

    @Test fun documentExportCopiesTheOriginalPngToOnlyTheGrantedUri() = runBlocking {
        val original = File(sharedDir, name)
        val saved = File(sharedDir, "copy-$name")
        try {
            writePng(original)
            val uri = FileProvider.getUriForFile(context, ChartShare.authority(context.packageName), saved)
            ChartShare.saveToDocument(context, original.name, uri)
            assertArrayEquals(original.readBytes(), saved.readBytes())
        } finally {
            saved.delete()
            original.delete()
        }
        Unit
    }

    @SdkSuppress(minSdkVersion = Build.VERSION_CODES.Q)
    @Test fun galleryPublishesTheExactImageUnderPicturesWithNoPendingFlag() = runBlocking {
        val original = File(sharedDir, name)
        var published: Uri? = null
        try {
            writePng(original)
            val uri = ChartShare.saveToGallery(context, original)
            published = uri
            val columns = arrayOf(MediaStore.Images.Media.DISPLAY_NAME, MediaStore.Images.Media.MIME_TYPE,
                MediaStore.Images.Media.RELATIVE_PATH, MediaStore.Images.Media.IS_PENDING)
            checkNotNull(resolver.query(uri, columns, null, null, null)).use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(name, cursor.getString(0))
                assertEquals("image/png", cursor.getString(1))
                assertEquals("Pictures/${context.getString(com.neatcode.tabgreater.R.string.app_name)}/", cursor.getString(2))
                assertEquals(0, cursor.getInt(3))
            }
            val raw = checkNotNull(resolver.openInputStream(uri)).use { it.readBytes() }
            assertArrayEquals(original.readBytes(), raw)
            val decoded = BitmapFactory.decodeByteArray(raw, 0, raw.size)
            assertEquals(31, decoded.width)
            assertEquals(47, decoded.height)
            decoded.recycle()
        } finally {
            published?.let { resolver.delete(it, null, null) }
            original.delete()
        }
        Unit
    }

    @SdkSuppress(minSdkVersion = Build.VERSION_CODES.Q)
    @Test fun failedCopyDoesNotPublishOrLeaveAnEmptyGalleryImage() = runBlocking {
        val missing = File(sharedDir, name)
        val failure = runCatching { ChartShare.saveToGallery(context, missing) }.exceptionOrNull()
        assertTrue(failure is IOException)
        val images = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val query = "${MediaStore.Images.Media.DISPLAY_NAME} = ?"
        checkNotNull(resolver.query(images, arrayOf(MediaStore.Images.Media._ID), query, arrayOf(name), null)).use {
            assertEquals(0, it.count)
        }
        Unit
    }
}
