package dev.apksim.composeapp

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.os.Build
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import android.provider.CalendarContract.Instances
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class CalendarProviderTest {
  @Test fun localCalendar() {
    assumeTrue(Build.FINGERPRINT == "robolectric")
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val context = instrumentation.targetContext
    val resolver = context.contentResolver
    fun count() = resolver.query(Calendars.CONTENT_URI, arrayOf("_id"), null, null, null)!!.use { it.count }
    fun denied(action: () -> Unit) {
      assertTrue(runCatching(action).exceptionOrNull() is SecurityException)
    }
    denied { count() }
    instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.READ_CALENDAR)
    assertEquals(1, count())
    val values = ContentValues().apply { put(Calendars.CALENDAR_DISPLAY_NAME, "Local") }
    denied { resolver.insert(Calendars.CONTENT_URI, values) }
    instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.WRITE_CALENDAR)
    val calendar = resolver.insert(Calendars.CONTENT_URI, values)!!
    val id = ContentUris.parseId(calendar)
    resolver.insert(Events.CONTENT_URI, ContentValues().apply {
      put(Events.CALENDAR_ID, id)
      put(Events.DTSTART, 100L)
      put(Events.DTEND, 200L)
    })!!
    fun instances(from: Long, to: Long): Int {
      val uri = Instances.CONTENT_URI.buildUpon().appendPath("$from").appendPath("$to").build()
      return resolver.query(uri, arrayOf(Instances.EVENT_ID), "calendar_id = ?", arrayOf(id.toString()), null)!!.use { it.count }
    }
    assertEquals(1, instances(150, 250))
    assertEquals(0, instances(200, 250))
    assertEquals(1, resolver.delete(calendar, null, null))
    assertEquals(0, instances(150, 250))
    assertEquals(1, count())
  }
}
