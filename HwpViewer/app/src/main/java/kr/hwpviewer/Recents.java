package kr.hwpviewer;

import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;

import java.util.ArrayList;
import java.util.List;

/** 최근 문서 목록(SharedPreferences) + 파일 이름 조회 */
final class Recents {
    private static final String PREF = "recents", KEY = "list";
    private static final int MAX = 30;

    static final class Item {
        final Uri uri; final String name;
        Item(Uri uri, String name) { this.uri = uri; this.name = name; }
    }

    static List<Item> load(Context c) {
        List<Item> r = new ArrayList<>();
        String s = c.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString(KEY, "");
        for (String line : s.split("\n")) {
            int t = line.indexOf('\t');
            if (t > 0) r.add(new Item(Uri.parse(line.substring(0, t)), line.substring(t + 1)));
        }
        return r;
    }

    private static void save(Context c, List<Item> items) {
        StringBuilder sb = new StringBuilder();
        for (Item i : items) {
            sb.append(i.uri.toString()).append('\t').append(i.name.replace('\n', ' ').replace('\t', ' ')).append('\n');
        }
        SharedPreferences.Editor e = c.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit();
        e.putString(KEY, sb.toString()).apply();
    }

    static void add(Context c, Uri uri, String name) {
        List<Item> items = load(c);
        for (int i = items.size() - 1; i >= 0; i--) if (items.get(i).uri.equals(uri)) items.remove(i);
        items.add(0, new Item(uri, name));
        while (items.size() > MAX) items.remove(items.size() - 1);
        save(c, items);
    }

    static void remove(Context c, Uri uri) {
        List<Item> items = load(c);
        for (int i = items.size() - 1; i >= 0; i--) if (items.get(i).uri.equals(uri)) items.remove(i);
        save(c, items);
    }

    static void clear(Context c) { save(c, new ArrayList<Item>()); }

    static String displayName(Context c, Uri uri) {
        String name = null;
        if ("content".equals(uri.getScheme())) {
            try (Cursor cur = c.getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
                if (cur != null && cur.moveToFirst() && !cur.isNull(0)) name = cur.getString(0);
            } catch (Exception ignored) { }
        }
        if (name == null) name = uri.getLastPathSegment();
        if (name == null) name = "문서";
        int slash = name.lastIndexOf('/');
        return slash >= 0 ? name.substring(slash + 1) : name;
    }
}
