package com.praiselab.horizon;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/** The home screen layout, persisted as JSON in app-private storage. */
final class Store {
    final File file, bak;
    private final File backups;
    final List<Item> items = new ArrayList<>();
    long nextId = 1;
    /** Set when the layout file couldn't be read and an earlier copy was loaded instead. */
    String recoveredFrom;

    Store(Context c) {
        file = new File(c.getFilesDir(), "workspace.json");
        bak = new File(c.getFilesDir(), "workspace.json.bak");
        backups = new File(c.getFilesDir(), "backups");
        load();
    }

    /**
     * Reads the layout. If the file can't be read, it is kept aside (workspace.json.bad) and the last good copy
     * is used, then the newest daily snapshot; only when there is none does Home start over.
     */
    void load() {
        items.clear();
        nextId = 1;
        recoveredFrom = null;
        if (!file.exists() && !bak.exists()) return; // first run
        if (file.exists() && read(file)) return;
        if (file.exists()) file.renameTo(new File(file.getPath() + ".bad"));
        if (bak.exists() && read(bak)) { recoveredFrom = "copy"; save(); return; }
        File[] snaps = backups.listFiles((d, n) -> n.endsWith(".json"));
        if (snaps != null) {
            java.util.Arrays.sort(snaps, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
            for (File f : snaps) {
                try {
                    JSONObject ws = new JSONObject(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8)).optJSONObject("workspace");
                    if (ws != null && parse(ws)) { recoveredFrom = "snapshot"; save(); return; }
                } catch (Exception ignored) { }
            }
        }
    }

    private boolean read(File f) {
        try { return parse(new JSONObject(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8))); }
        catch (Exception e) { items.clear(); return false; }
    }

    /** One item that can't be read is skipped; the rest load. */
    private boolean parse(JSONObject o) {
        items.clear();
        JSONArray a = o.optJSONArray("items");
        if (a == null) return false;
        long max = 0;
        for (int i = 0; i < a.length(); i++) {
            JSONObject j = a.optJSONObject(i);
            if (j == null) continue;
            try { Item it = Item.from(j); items.add(it); max = Math.max(max, it.id); } catch (Exception ignored) { }
        }
        nextId = Math.max(o.optLong("nextId", 1), max + 1);
        return true;
    }

    private static final java.util.concurrent.ExecutorService IO = java.util.concurrent.Executors.newSingleThreadExecutor();

    /** Snapshots the layout on the main thread (fast), writes it in the background (in order, never torn). */
    void save() {
        final byte[] data;
        try {
            JSONArray a = new JSONArray();
            for (Item i : items) a.put(i.json());
            data = new JSONObject().put("version", 1).put("nextId", nextId).put("items", a)
                    .toString().getBytes(StandardCharsets.UTF_8);
        } catch (Exception e) { return; }
        IO.execute(() -> {
            try {
                // on disk before it replaces anything; the file it replaces is kept as the last good copy
                File tmp = new File(file.getPath() + ".tmp");
                try (java.io.FileOutputStream out = new java.io.FileOutputStream(tmp)) {
                    out.write(data);
                    out.getFD().sync();
                }
                if (file.exists()) Files.copy(file.toPath(), bak.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                if (!tmp.renameTo(file)) Files.write(file.toPath(), data);
            } catch (Exception ignored) { }
        });
        if (onSave != null) onSave.run();
    }

    /** Runs after every save, on the main thread. */
    Runnable onSave;

    /** Everything on Home, as text (see History). */
    String text() {
        JSONArray a = new JSONArray();
        try { for (Item i : items) a.put(i.json()); } catch (org.json.JSONException ignored) { }
        return a.toString();
    }

    /** Puts such a text back. Numbers already given out are not used again. */
    boolean set(String text) {
        long next = nextId;
        List<Item> was = new ArrayList<>(items);
        try {
            if (parse(new JSONObject().put("items", new JSONArray(text)))) { nextId = Math.max(next, nextId); return true; }
        } catch (org.json.JSONException ignored) { }
        items.clear();
        items.addAll(was);
        nextId = next;
        return false;
    }

    Item add(Item i) {
        i.id = nextId++;
        items.add(i);
        return i;
    }

    Item byId(long id) {
        for (Item i : items) if (i.id == id) return i;
        return null;
    }

    void remove(Item i) {
        items.remove(i);
        if (i.type == Item.FOLDER || i.type == Item.STACK) items.removeIf(c -> c.container == i.id);
    }

    List<Item> on(long container, int screen) {
        List<Item> out = new ArrayList<>();
        for (Item i : items)
            if (i.container == container && ((container != Item.DESKTOP && container != Item.PANEL) || i.screen == screen)) out.add(i);
        return out;
    }

    List<Item> children(long folder) {
        List<Item> out = new ArrayList<>();
        for (Item i : items) if (i.container == folder) out.add(i);
        out.sort((a, b) -> Integer.compare(a.x, b.x));
        return out;
    }

    int screens() {
        int m = 1;
        for (Item i : items) if (i.container == Item.DESKTOP) m = Math.max(m, i.screen + 1);
        return m;
    }

    boolean[][] grid(long container, int screen, int cols, int rows, Item ignore) {
        boolean[][] g = new boolean[cols][rows];
        for (Item i : on(container, screen)) {
            if (i == ignore || (ignore != null && i.id == ignore.id && ignore.id != 0)) continue;
            if (i.away) continue; // an app that can't be shown doesn't hold its cells against drops
            for (int x = i.x; x < i.x + i.spanX && x < cols; x++)
                for (int y = i.y; y < i.y + i.spanY && y < rows; y++)
                    if (x >= 0 && y >= 0) g[x][y] = true;
        }
        return g;
    }

    static boolean fits(boolean[][] g, int x, int y, int sx, int sy) {
        if (x < 0 || y < 0 || x + sx > g.length || g.length == 0 || y + sy > g[0].length) return false;
        for (int i = x; i < x + sx; i++) for (int j = y; j < y + sy; j++) if (g[i][j]) return false;
        return true;
    }

    int[] findFree(long container, int screen, int cols, int rows, int sx, int sy, Item ignore) {
        boolean[][] g = grid(container, screen, cols, rows, ignore);
        for (int y = 0; y + sy <= rows; y++)
            for (int x = 0; x + sx <= cols; x++)
                if (fits(g, x, y, sx, sy)) return new int[]{x, y};
        return null;
    }

    int[] nearestFree(long container, int screen, int cols, int rows, int sx, int sy, Item ignore, int tx, int ty) {
        boolean[][] g = grid(container, screen, cols, rows, ignore);
        int[] best = null;
        double bd = Double.MAX_VALUE;
        for (int y = 0; y + sy <= rows; y++)
            for (int x = 0; x + sx <= cols; x++) {
                if (!fits(g, x, y, sx, sy)) continue;
                double d = Math.hypot(x - tx, (y - ty) * 1.001); // on a tie, stay in the same row
                if (d < bd) { bd = d; best = new int[]{x, y}; }
            }
        return best;
    }

    /** Drops empty home pages in the middle or at the end; returns true when anything moved. */
    boolean compact() {
        int n = screens(), out = 0;
        boolean changed = false;
        for (int s = 0; s < n; s++) {
            boolean empty = true;
            for (Item i : items) if (i.container == Item.DESKTOP && i.screen == s) { empty = false; break; }
            if (empty && s > 0) { changed = true; continue; }
            if (out != s) for (Item i : items) if (i.container == Item.DESKTOP && i.screen == s) i.screen = out;
            out++;
        }
        return changed;
    }
}
