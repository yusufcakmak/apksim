package dev.apksim.composeapp

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.Parcel
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class LocalBillingTest {
  @Test fun readOnlyCatalog() {
    assumeTrue(Build.FINGERPRINT == "robolectric")
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val context = instrumentation.targetContext
    val intent = Intent("com.android.vending.billing.InAppBillingService.BIND").setPackage("com.android.vending")
    if (System.getenv("APKSIM_BILLING_CATALOG").isNullOrBlank()) {
      assertTrue(context.packageManager.queryIntentServices(intent, 0).isEmpty())
      return
    }
    lateinit var binder: IBinder
    val connection = object : ServiceConnection {
      override fun onServiceConnected(name: ComponentName, service: IBinder) { binder = service }
      override fun onServiceDisconnected(name: ComponentName) {}
    }
    instrumentation.runOnMainSync { assertTrue(context.bindService(intent, connection, Context.BIND_AUTO_CREATE)) }
    instrumentation.waitForIdleSync()
    fun call(code: Int): Bundle {
      val data = Parcel.obtain()
      val reply = Parcel.obtain()
      try {
        data.writeInterfaceToken("com.android.vending.billing.IInAppBillingService")
        data.writeInt(17)
        data.writeString(context.packageName)
        data.writeString("subs")
        data.writeInt(1)
        Bundle().apply { putStringArrayList("ITEM_ID_LIST", arrayListOf("test_plan")) }.writeToParcel(data, 0)
        assertTrue(binder.transact(code, data, reply, 0))
        reply.readException()
        assertEquals(1, reply.readInt())
        return Bundle.CREATOR.createFromParcel(reply)
      } finally {
        data.recycle()
        reply.recycle()
      }
    }
    try {
      assertEquals(1, call(901).getStringArrayList("DETAILS_LIST")!!.size)
      assertTrue(call(11).getStringArrayList("INAPP_PURCHASE_DATA_LIST")!!.isEmpty())
      val buy = call(8)
      assertEquals(3, buy.getInt("RESPONSE_CODE"))
      assertFalse(buy.containsKey("BUY_INTENT"))
    } finally {
      context.unbindService(connection)
    }
  }
}
