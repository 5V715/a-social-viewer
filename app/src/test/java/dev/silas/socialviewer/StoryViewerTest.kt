package dev.silas.socialviewer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StoryViewerTest {

    @Test
    fun `search-box viewers open as is, template viewers get the username`() {
        assertTrue(StoryViewer.needsSearch("https://storiesig.info/"))
        assertEquals("https://storiesig.info/", StoryViewer.urlFor("https://storiesig.info/", "pascalweick"))
        assertFalse(StoryViewer.needsSearch("https://viewer.example/u/{user}"))
        assertEquals("https://viewer.example/u/pascal.weick", StoryViewer.urlFor("https://viewer.example/u/{user}", "@pascal.weick"))
    }

    @Test
    fun `validation and host`() {
        assertTrue(StoryViewer.isValid(StoryViewer.DEFAULT))
        assertFalse(StoryViewer.isValid("http://insecure.example/"))
        assertFalse(StoryViewer.isValid("javascript:alert(1)"))
        assertFalse(StoryViewer.isValid(""))
        assertEquals("storiesig.info", StoryViewer.host("https://storiesig.info/en/"))
        assertNull(StoryViewer.host("not a url"))
    }

    @Test
    fun `viewer host stays in the app only when configured`() {
        val url = "https://storiesig.info/en/"
        assertEquals(Sites.Action.OPEN_EXTERNALLY, Sites.classify(url))
        assertEquals(Sites.Action.LOAD_IN_APP, Sites.classify(url, setOf("storiesig.info")))
        assertEquals(Sites.Action.LOAD_IN_APP, Sites.classify("https://cdn.storiesig.info/x.jpg", setOf("storiesig.info")))
        assertEquals(Sites.Action.OPEN_EXTERNALLY, Sites.classify("https://notstoriesig.info/", setOf("storiesig.info")))
        assertEquals(Sites.Action.BLOCK, Sites.classify("https://play.google.com/store", setOf("play.google.com")))
    }
}
