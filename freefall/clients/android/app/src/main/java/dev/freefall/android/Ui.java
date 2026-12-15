package dev.freefall.android;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.*;
import android.widget.*;

final class Ui {
  static final int ORANGE = 0xFFFF6233,
      INK = 0xFF15171C,
      MUTED = 0xFF717784,
      BG = 0xFFF7F7F9,
      LINE = 0xFFE8E9ED;

  static int dp(Context c, float n) {
    return (int) (n * c.getResources().getDisplayMetrics().density + .5f);
  }

  static GradientDrawable bg(int color, float radius, Context c) {
    GradientDrawable b = new GradientDrawable();
    b.setColor(color);
    b.setCornerRadius(dp(c, radius));
    return b;
  }

  static TextView text(Context c, String s, int size, int color, boolean bold) {
    TextView t = new TextView(c);
    t.setText(s);
    t.setTextSize(size);
    t.setTextColor(color);
    if (bold) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    t.setGravity(Gravity.CENTER_VERTICAL);
    return t;
  }

  static LinearLayout col(Context c) {
    LinearLayout l = new LinearLayout(c);
    l.setOrientation(1);
    return l;
  }

  static LinearLayout row(Context c) {
    LinearLayout l = new LinearLayout(c);
    l.setGravity(Gravity.CENTER_VERTICAL);
    return l;
  }

  static void pad(View v, int n) {
    int p = dp(v.getContext(), n);
    v.setPadding(p, p, p, p);
  }

  static void gap(LinearLayout l, int h) {
    View v = new View(l.getContext());
    l.addView(v, new LinearLayout.LayoutParams(1, dp(l.getContext(), h)));
  }

  static Button button(Context c, String s, boolean primary, Runnable r) {
    Button b = new Button(c);
    b.setText(s);
    b.setTextSize(14);
    b.setAllCaps(false);
    b.setTextColor(primary ? Color.WHITE : INK);
    b.setBackground(bg(primary ? ORANGE : 0xFFF0F1F4, 14, c));
    b.setMinHeight(dp(c, 48));
    b.setOnClickListener(v -> r.run());
    return b;
  }

  static LinearLayout card(Context c) {
    LinearLayout l = col(c);
    pad(l, 18);
    l.setBackground(bg(Color.WHITE, 20, c));
    return l;
  }

  static void add(LinearLayout parent, View child) {
    parent.addView(child, new LinearLayout.LayoutParams(-1, -2));
  }
}
