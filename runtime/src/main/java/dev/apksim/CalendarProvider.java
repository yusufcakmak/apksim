package dev.apksim;

import android.Manifest;
import android.app.Application;
import android.content.ContentProvider;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.pm.ProviderInfo;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.net.Uri;
import android.provider.CalendarContract;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import org.robolectric.shadows.ShadowContentResolver;

/** Local calendars in the simulated device slot. No account sync or host calendar access. */
final class CalendarProvider extends ContentProvider {
  private static CalendarProvider registered;
  private SQLiteDatabase db;
  private Path slot;

  static void install(Application app) {
    reset();
    ProviderInfo info = new ProviderInfo();
    info.authority = CalendarContract.AUTHORITY;
    info.name = CalendarProvider.class.getName();
    info.packageName = "com.android.providers.calendar";
    info.applicationInfo = app.getApplicationInfo();
    info.exported = true;
    info.readPermission = Manifest.permission.READ_CALENDAR;
    info.writePermission = Manifest.permission.WRITE_CALENDAR;
    registered = new CalendarProvider();
    registered.attachInfo(app, info);
    ShadowContentResolver.registerProviderInternal(info.authority, registered);
  }

  static void reset() {
    if (registered != null) registered.shutdown();
    registered = null;
  }

  @Override public synchronized void shutdown() {
    if (db != null) db.close();
    db = null;
  }

  @Override public boolean onCreate() { return true; }

  private SQLiteDatabase database(boolean write) {
    getContext().enforceCallingOrSelfPermission(write ? getWritePermission() : getReadPermission(), "Calendar access");
    Path current = SlotDevice.currentDir();
    if (db != null && Objects.equals(slot, current)) return db;
    shutdown();
    slot = current;
    SQLiteDatabase d = slot == null ? SQLiteDatabase.create(null)
        : SQLiteDatabase.openOrCreateDatabase(slot.resolve("calendar.db").toFile(), null);
    try {
      d.setForeignKeyConstraintsEnabled(true);
      if (d.getVersion() == 0) initialize(d);
      return db = d;
    } catch (RuntimeException e) {
      d.close();
      throw e;
    }
  }

  private static void initialize(SQLiteDatabase d) {
    d.beginTransaction();
    try {
      String id = " (_id INTEGER PRIMARY KEY AUTOINCREMENT, ";
      String event = id + "event_id INTEGER NOT NULL REFERENCES events(_id) ON DELETE CASCADE, ";
      d.execSQL("CREATE TABLE calendars" + id + "account_name TEXT, account_type TEXT, name TEXT, calendar_displayName TEXT,"
          + " calendar_color INTEGER, calendar_access_level INTEGER DEFAULT 700, ownerAccount TEXT, visible INTEGER DEFAULT 1,"
          + " sync_events INTEGER DEFAULT 1, isPrimary INTEGER DEFAULT 0, calendar_timezone TEXT)");
      d.execSQL("INSERT INTO calendars (account_name,account_type,name,calendar_displayName,ownerAccount,isPrimary,calendar_color)"
          + " VALUES ('local','LOCAL','Device','Device','local',1,-16744193)");
      d.execSQL("CREATE TABLE events" + id + "calendar_id INTEGER NOT NULL REFERENCES calendars(_id) ON DELETE CASCADE,"
          + " title TEXT, description TEXT, eventLocation TEXT, dtstart INTEGER, dtend INTEGER, duration TEXT,"
          + " allDay INTEGER DEFAULT 0, availability INTEGER DEFAULT 0, eventStatus INTEGER DEFAULT 1,"
          + " eventTimezone TEXT, eventEndTimezone TEXT, rrule TEXT, customAppUri TEXT, hasAlarm INTEGER DEFAULT 0)");
      d.execSQL("CREATE TABLE reminders" + event + "minutes INTEGER, method INTEGER)");
      d.execSQL("CREATE TABLE attendees" + event + "attendeeName TEXT, attendeeEmail TEXT, attendeeRelationship INTEGER,"
          + " attendeeType INTEGER, attendeeStatus INTEGER)");
      d.setVersion(1);
      d.setTransactionSuccessful();
    } finally {
      d.endTransaction();
    }
  }

  private record Target(String table, String where) {}

  private static Target target(Uri uri, String selection, boolean query) {
    List<String> path = uri.getPathSegments();
    String table;
    String scope = null;
    if (query && path.size() == 4 && path.get(0).equals("instances") && path.get(1).equals("when")) {
      table = "(SELECT *, _id AS event_id, dtstart AS [begin], dtend AS [end] FROM events)";
      scope = "dtstart < " + Long.parseLong(path.get(3)) + " AND dtend > " + Long.parseLong(path.get(2));
    } else {
      if (path.isEmpty() || path.size() > 2 || !List.of("calendars", "events", "reminders", "attendees").contains(path.get(0)))
        throw new IllegalArgumentException("Unsupported calendar URI " + uri);
      table = path.get(0);
      if (path.size() == 2) scope = "_id = " + ContentUris.parseId(uri);
    }
    if (scope == null) return new Target(table, selection);
    return new Target(table, selection == null || selection.isEmpty() ? scope : scope + " AND (" + selection + ")");
  }

  @Override public String getType(Uri uri) {
    Target t = target(uri, null, true);
    String prefix = t.where == null ? "vnd.android.cursor.dir/" : "vnd.android.cursor.item/";
    return switch (t.table) {
      case "calendars" -> prefix + "calendar";
      case "events" -> prefix + "event";
      default -> null;
    };
  }

  // javac does not see the accessor Robolectric adds to framework classes.
  public Object $$robo$getData() {
    try {
      java.lang.reflect.Field f = ContentProvider.class.getDeclaredField("__robo_data__");
      return f.get(this);
    } catch (ReflectiveOperationException e) {
      return null;
    }
  }

  @Override public synchronized Cursor query(Uri uri, String[] projection, String selection, String[] args, String order) {
    Target t = target(uri, selection, true);
    Cursor cursor = database(false).query(t.table, projection, t.where, args, null, null, order);
    cursor.setNotificationUri(getContext().getContentResolver(), uri);
    return cursor;
  }

  private static void validate(ContentValues values) {
    if (values.get("rrule") != null) throw new UnsupportedOperationException("Recurring events are not supported");
  }

  @Override public synchronized Uri insert(Uri uri, ContentValues values) {
    Target t = target(uri, null, false);
    if (t.where != null) throw new IllegalArgumentException("Expected a collection URI");
    validate(values);
    long id = database(true).insertOrThrow(t.table, null, values);
    changed(uri, 1);
    return ContentUris.withAppendedId(uri.buildUpon().clearQuery().build(), id);
  }

  @Override public synchronized int update(Uri uri, ContentValues values, String selection, String[] args) {
    Target t = target(uri, selection, false);
    validate(values);
    return changed(uri, database(true).update(t.table, values, t.where, args));
  }

  @Override public synchronized int delete(Uri uri, String selection, String[] args) {
    Target t = target(uri, selection, false);
    return changed(uri, database(true).delete(t.table, t.where, args));
  }

  private int changed(Uri uri, int count) {
    if (count > 0) getContext().getContentResolver().notifyChange(uri, null, false);
    return count;
  }
}
