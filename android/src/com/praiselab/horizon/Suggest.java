package com.praiselab.horizon;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.BooleanSupplier;

/** Google's autocomplete. It knows nothing of most whole sentences, so those are asked again by their key words. */
final class Suggest {
    static final int MAX = 6;
    private static final int ASKS = 7;

    /** Words that say nothing about the subject. */
    private static final Set<String> FILLER = new HashSet<>(Arrays.asList(("a an the is are was were be been am do does did can could will would should shall may might "
            + "how what why when where which who whom whose to of in on at for from by with and or if it its this that these those my your our his her their i you we he she they me us "
            + "have has had there here so than then as about into not no").split(" ")));

    private static final ExecutorService POOL = Executors.newFixedThreadPool(4);
    /** What came back lately, so deleting a letter shows its suggestions at once. */
    private static final Map<String, List<String>> SEEN = Collections.synchronizedMap(new LinkedHashMap<String, List<String>>(64, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, List<String>> e) { return size() > 120; }
    });

    /** What Google offers for q, best first; null if it could not be reached or you have typed on. Blocks: never on the main thread. */
    static List<String> of(String q, BooleanSupplier stale) {
        List<String> out = ask(q);
        if (out == null || stale.getAsBoolean()) return null;
        if (!others(out, q).isEmpty()) return others(out, q);
        List<Future<List<String>>> asked = new ArrayList<>();
        for (String s : shorter(q)) asked.add(POOL.submit(() -> stale.getAsBoolean() ? null : ask(s)));
        Set<String> all = new LinkedHashSet<>();
        for (Future<List<String>> f : asked) {
            try { List<String> r = f.get(); if (r != null) all.addAll(r); } catch (Exception ignored) { }
        }
        return stale.getAsBoolean() ? null : others(near(new ArrayList<>(all), q), q);
    }

    private static List<String> others(List<String> in, String q) {
        List<String> out = new ArrayList<>();
        for (String s : in) if (out.size() < MAX && !s.equalsIgnoreCase(q.trim()) && !s.startsWith("= ")) out.add(s); // sums are answered here
        return out;
    }

    private static List<String> words(String q) {
        List<String> out = new ArrayList<>();
        for (String w : q.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{M}\\p{N}']+")) if (!w.isEmpty()) out.add(w);
        return out;
    }

    private static List<String> keys(String q) {
        List<String> out = new ArrayList<>();
        for (String w : words(q)) if (!FILLER.contains(w) && !out.contains(w)) out.add(w);
        return out;
    }

    /** The same search in fewer words: the key words, those with one left out (or three in a row, if there are many), then the start of the sentence. */
    static List<String> shorter(String q) {
        List<String> k = keys(q), w = words(q);
        Set<String> out = new LinkedHashSet<>();
        if (!q.matches(".*\\p{L}.*")) return new ArrayList<>(); // a sum or a phone number: part of it means nothing
        if (k.size() > 1) out.add(String.join(" ", k));
        if (k.size() > 4) for (int i = 0; i + 3 <= k.size() && out.size() < ASKS - 1; i++) out.add(String.join(" ", k.subList(i, i + 3)));
        else if (k.size() > 2) for (int i = k.size() - 1; i >= 0 && out.size() < ASKS - 2; i--) {
            List<String> less = new ArrayList<>(k);
            less.remove(i);
            out.add(String.join(" ", less));
        }
        for (int n = w.size() - 1; n >= Math.max(2, w.size() - 2); n--) out.add(String.join(" ", w.subList(0, n)));
        out.remove(String.join(" ", w));
        return new ArrayList<>(out);
    }

    /** Those that share two of q's key words (one, if it has only two), the closest first. */
    static List<String> near(List<String> in, String q) {
        List<String> k = keys(q);
        if (k.isEmpty()) k = words(q);
        Map<String, Integer> score = new HashMap<>();
        List<String> out = new ArrayList<>();
        for (String s : in) {
            List<String> has = words(s);
            int n = 0;
            for (String w : k) for (String h : has) if (h.startsWith(stem(w))) { n++; break; }
            if (n < (k.size() > 2 ? 2 : 1)) continue;
            score.put(s, n);
            out.add(s);
        }
        out.sort((a, b) -> score.get(b) - score.get(a)); // stable: Google's own order within a score
        return out;
    }

    /** "kills" and "killing" are both "kill", near enough. */
    private static String stem(String w) { return w.substring(0, Math.min(w.length(), Math.max(4, w.length() - 3))); }

    /** Every word of q starts a word of text: "gut para" finds "does paracetamol affect the gut". */
    static boolean matches(String text, String q) {
        List<String> has = words(text), want = words(q);
        for (String w : want) {
            boolean found = false;
            for (String h : has) if (h.startsWith(w)) { found = true; break; }
            if (!found) return false;
        }
        return !want.isEmpty();
    }

    private static List<String> ask(String q) {
        String key = q.trim().toLowerCase(Locale.ROOT);
        List<String> known = SEEN.get(key);
        if (known != null) return known;
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL("https://suggestqueries.google.com/complete/search?client=firefox&ie=utf-8&oe=utf-8&hl="
                    + Locale.getDefault().getLanguage() + "&q=" + URLEncoder.encode(q.trim(), "UTF-8")).openConnection();
            c.setConnectTimeout(2500);
            c.setReadTimeout(2500);
            StringBuilder sb = new StringBuilder();
            try (BufferedReader r = new BufferedReader(new InputStreamReader(c.getInputStream(), "UTF-8"))) {
                for (String line; (line = r.readLine()) != null; ) sb.append(line);
            }
            org.json.JSONArray a = new org.json.JSONArray(sb.toString()).getJSONArray(1);
            List<String> out = new ArrayList<>();
            for (int i = 0; i < a.length(); i++) out.add(a.getString(i));
            SEEN.put(key, out);
            return out;
        } catch (Exception e) {
            if (c != null) c.disconnect();
            return null;
        }
    }

    private Suggest() { }
}
