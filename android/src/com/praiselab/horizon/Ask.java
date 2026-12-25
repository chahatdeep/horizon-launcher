package com.praiselab.horizon;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.graphics.drawable.ColorDrawable;
import android.text.InputFilter;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/** Two small questions: a line of text, and which apps. */
final class Ask {
    private Ask() { }

    /** Over Home: the Home button closes it. */
    static void known(Activity a, Dialog d) { if (a instanceof Launcher) ((Launcher) a).dialog = d; }

    /** A rounded card over the keyboard. Saving nothing clears the line. */
    static void line(Activity a, boolean dark, String title, String hint, String now, Consumer<String> save) {
        int ink = dark ? 0xffffffff : 0xff000000, blue = dark ? 0xff0a84ff : 0xff007aff;
        Dialog d = new Dialog(a, android.R.style.Theme_DeviceDefault_Dialog_NoActionBar);
        LinearLayout card = new LinearLayout(a);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(U.dp(20), U.dp(20), U.dp(20), U.dp(14));
        card.setBackground(U.round(dark ? 0xff2c2c2e : 0xfff2f2f7, 30));
        TextView h = U.text(a, 18, ink, U.MEDIUM);
        h.setText(title);
        h.setGravity(Gravity.CENTER);
        card.addView(h, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        EditText e = new EditText(a);
        e.setText(now);
        e.setSelection(e.length());
        e.setHint(hint);
        e.setTextColor(ink);
        e.setHintTextColor(U.alpha(ink, 0.45f));
        e.setTextSize(17);
        e.setSingleLine(true);
        e.setFilters(new InputFilter[]{new InputFilter.LengthFilter(Next.MAX)});
        e.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        e.setImeOptions(EditorInfo.IME_ACTION_DONE);
        e.setBackground(U.round(dark ? 0xff1c1c1e : 0xffffffff, 18));
        e.setPadding(U.dp(16), U.dp(14), U.dp(16), U.dp(14));
        LinearLayout.LayoutParams el = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        el.setMargins(0, U.dp(16), 0, U.dp(14));
        card.addView(e, el);
        Runnable done = () -> { save.accept(e.getText().toString().trim()); d.dismiss(); };
        LinearLayout foot = new LinearLayout(a);
        foot.addView(button(a, "Cancel", dark ? 0xff3a3a3c : 0xffe3e3e8, ink, d::dismiss), cell());
        foot.addView(button(a, "Save", blue, 0xffffffff, done), cell());
        card.addView(foot);
        e.setOnEditorActionListener((v, id, k) -> { done.run(); return true; });
        d.setContentView(card);
        d.getWindow().setBackgroundDrawable(new ColorDrawable(0));
        d.getWindow().setLayout(Math.min(a.getResources().getDisplayMetrics().widthPixels - U.dp(40), U.dp(420)), WindowManager.LayoutParams.WRAP_CONTENT);
        d.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE | WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        d.show();
        known(a, d);
        e.requestFocus();
    }

    private static LinearLayout.LayoutParams cell() {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, U.dp(48), 1);
        p.setMargins(U.dp(4), 0, U.dp(4), 0);
        return p;
    }

    static TextView button(Activity a, String text, int fill, int ink, Runnable r) {
        TextView t = U.text(a, 16, ink, U.MEDIUM);
        t.setText(text);
        t.setGravity(Gravity.CENTER);
        t.setBackground(new android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(U.alpha(ink, 0.16f)), U.round(fill, 24), null));
        t.setOnClickListener(v -> r.run());
        return t;
    }

    /** The chosen apps come first. */
    static void apps(Activity a, boolean dark, String title, List<Apps.App> from, Set<String> on, Consumer<Set<String>> save) {
        List<Apps.App> all = new ArrayList<>();
        for (Apps.App x : from) if (on.contains(x.key)) all.add(x);
        for (Apps.App x : from) if (!on.contains(x.key)) all.add(x);
        String[] names = new String[all.size()];
        boolean[] in = new boolean[all.size()];
        for (int i = 0; i < names.length; i++) { names[i] = all.get(i).label; in[i] = on.contains(all.get(i).key); }
        known(a, new AlertDialog.Builder(a, dark ? android.R.style.Theme_DeviceDefault_Dialog_Alert : android.R.style.Theme_DeviceDefault_Light_Dialog_Alert)
                .setTitle(title)
                .setMultiChoiceItems(names, in, (d, w, yes) -> in[w] = yes)
                .setPositiveButton("Done", (d, w) -> {
                    Set<String> out = new HashSet<>();
                    for (int i = 0; i < in.length; i++) if (in[i]) out.add(all.get(i).key);
                    save.accept(out);
                })
                .setNegativeButton("Cancel", null)
                .show());
    }
}
