package io.github.mazengomaa.heatblend.capture

import android.net.Uri
import android.provider.MediaStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** On Android 10 (API 29) pending rows are only seen through setIncludePending; API 30+ uses the query argument. */
@RunWith(RobolectricTestRunner::class)
class PendingQueryUriTest {
    private val files: Uri = MediaStore.Files.getContentUri("external")

    @Test fun android10AsksForPendingRowsInTheUri() {
        val u = pendingQueryUri(files, sdkInt = 29)
        assertNotEquals(files, u)
        assertEquals("1", u.getQueryParameter("includePending"))
    }

    @Test fun android11KeepsTheUriAndUsesTheQueryArgument() {
        assertEquals(files, pendingQueryUri(files, sdkInt = 30))
    }
}
