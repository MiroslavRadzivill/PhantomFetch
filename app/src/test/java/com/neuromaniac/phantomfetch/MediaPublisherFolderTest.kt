package com.neuromaniac.phantomfetch

import com.neuromaniac.phantomfetch.data.DownloadFolderMode
import com.neuromaniac.phantomfetch.data.FetchSettings
import com.neuromaniac.phantomfetch.engine.MediaPublisher
import org.junit.Assert.assertEquals
import org.junit.Test

class MediaPublisherFolderTest {

    @Test
    fun sanitizeCustomSubdir_stripsTraversalAndInvalidChars() {
        assertEquals("Books/PDF", MediaPublisher.sanitizeCustomSubdir(" /Books/.././PDF/ "))
        assertEquals("Work/Clips", MediaPublisher.sanitizeCustomSubdir("Work\\Clips"))
        assertEquals("MyDir", MediaPublisher.sanitizeCustomSubdir("My:Dir*?"))
        assertEquals("", MediaPublisher.sanitizeCustomSubdir("../../../"))
        assertEquals("", MediaPublisher.sanitizeCustomSubdir("   "))
    }

    @Test
    fun describeFolder_reflectsSelectedMode() {
        assertEquals(
            "Download/PhantomFetch/Videos",
            MediaPublisher.describeFolder(FetchSettings(folderMode = DownloadFolderMode.DEFAULT), "Videos"),
        )
        assertEquals(
            "Download/",
            MediaPublisher.describeFolder(FetchSettings(folderMode = DownloadFolderMode.DOWNLOADS), "Videos"),
        )
        assertEquals(
            "Download/Books/PDF/",
            MediaPublisher.describeFolder(
                FetchSettings(folderMode = DownloadFolderMode.CUSTOM, customSubdir = "Books/PDF"),
                "Other",
            ),
        )
        assertEquals(
            "MySD/Saved",
            MediaPublisher.describeFolder(
                FetchSettings(
                    folderMode = DownloadFolderMode.CUSTOM,
                    customTreeUri = "content://com.android.externalstorage.documents/tree/primary%3AMySD%2FSaved",
                    customTreeLabel = "MySD/Saved",
                ),
                "Other",
            ),
        )
    }
}
