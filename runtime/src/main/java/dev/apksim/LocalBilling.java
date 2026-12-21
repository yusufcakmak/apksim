package dev.apksim;

import android.app.Application;
import android.content.ComponentName;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.ServiceInfo;
import android.os.Binder;
import android.os.Bundle;
import android.os.Parcel;
import android.os.RemoteException;
import java.util.ArrayList;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import static org.robolectric.Shadows.shadowOf;

/** Opt-in read-only BillingClient test catalog. Never issues a receipt, purchase intent or entitlement. */
final class LocalBilling extends Binder {
  private static final String STORE = "com.android.vending";
  private static final String ACTION = STORE + ".billing.InAppBillingService.BIND";
  private static final String DESCRIPTOR = STORE + ".billing.IInAppBillingService";
  private final JSONArray products;

  static void install(Application app) {
    String json = System.getenv("APKSIM_BILLING_CATALOG");
    if (json == null || json.isBlank()) return;
    LocalBilling binder;
    try {
      binder = new LocalBilling(new JSONArray(json));
    } catch (JSONException e) {
      throw new IllegalArgumentException("APKSIM_BILLING_CATALOG must be a JSON array", e);
    }
    var pm = shadowOf(app.getPackageManager());
    PackageInfo pkg = new PackageInfo();
    pkg.packageName = STORE;
    pkg.applicationInfo = new ApplicationInfo();
    pkg.applicationInfo.packageName = STORE;
    pkg.applicationInfo.enabled = true;
    pkg.applicationInfo.nonLocalizedLabel = "APKSim test catalog";
    pm.installPackage(pkg);
    ServiceInfo service = new ServiceInfo();
    service.packageName = STORE;
    service.name = STORE + ".LocalBillingService";
    service.applicationInfo = pkg.applicationInfo;
    service.exported = service.enabled = true;
    ComponentName name = new ComponentName(STORE, service.name);
    pm.addOrUpdateService(service);
    pm.addIntentFilterForService(name, new IntentFilter(ACTION));
    for (Intent intent : new Intent[] {new Intent(ACTION).setPackage(STORE), new Intent(ACTION).setComponent(name),
        new Intent(ACTION).setPackage(STORE).setComponent(name), new Intent().setComponent(name)}) {
      shadowOf(app).setComponentNameAndServiceForBindServiceForIntent(intent, name, binder);
    }
    System.err.println("[apksim] Local test prices only. Purchases disabled.");
  }

  LocalBilling(JSONArray products) {
    this.products = products;
    attachInterface(null, DESCRIPTOR);
  }

  @Override protected boolean onTransact(int code, Parcel in, Parcel out, int flags) throws RemoteException {
    if (code == INTERFACE_TRANSACTION) return super.onTransact(code, in, out, flags);
    if (out == null) return false;
    in.enforceInterface(DESCRIPTOR);
    int version = in.readInt();
    in.readString(); // caller package
    out.writeNoException();
    // IInAppBillingService.isBillingSupported / isBillingSupportedExtraParams / consumePurchase
    if (code == 1 || code == 10 || code == 5) {
      out.writeInt(code == 1 && version >= 3 && version <= 18 ? 0 : 3);
      return true;
    }
    Bundle result = new Bundle();
    result.putInt("RESPONSE_CODE", 0);
    switch (code) {
      case 1301 -> {
        if (in.readInt() != 0) Bundle.CREATOR.createFromParcel(in);
        var callback = in.readStrongBinder();
        result.putString("BILLING_CONFIG", "{\"countryCode\":\"US\"}");
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
          data.writeInterfaceToken(STORE + ".billing.IInAppBillingGetBillingConfigCallback");
          data.writeInt(1);
          result.writeToParcel(data, 0);
          callback.transact(1, data, reply, 0);
          reply.readException();
        } finally {
          data.recycle();
          reply.recycle();
        }
        return true;
      }
      case 901 -> {
        String type = in.readString();
        Bundle request = in.readInt() == 0 ? null : Bundle.CREATOR.createFromParcel(in);
        ArrayList<String> ids = request == null ? null : request.getStringArrayList("ITEM_ID_LIST");
        ArrayList<String> details = new ArrayList<>();
        for (int i = 0; ids != null && i < products.length(); i++) {
          JSONObject item = products.optJSONObject(i);
          if (item != null && item.optString("type").equals(type) && ids.contains(item.optString("productId")))
            details.add(item.toString());
        }
        result.putStringArrayList("DETAILS_LIST", details);
        System.err.println("[apksim] Test catalog " + type + " requested " + ids + ", matched " + details.size());
      }
      case 4, 11 -> {
        for (String key : new String[] {"INAPP_PURCHASE_ITEM_LIST", "INAPP_PURCHASE_DATA_LIST", "INAPP_DATA_SIGNATURE_LIST"})
          result.putStringArrayList(key, new ArrayList<>());
      }
      default -> {
        result.putInt("RESPONSE_CODE", 3);
        result.putString("DEBUG_MESSAGE", "APKSim test catalog is read-only");
      }
    }
    out.writeInt(1);
    result.writeToParcel(out, 0);
    return true;
  }
}
