package org.javpilot.mobile;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.widget.Button;

final class PlayerStyle {
  static final int CANVAS = 0xff101012, PANEL = 0xff242426, CONTROL = 0xff343437;
  static final int INK = 0xfff4f4f5, SUMMARY = 0xffb5b5bc, ACCENT = 0xff88b8ff, TONAL = 0xff293b55;

  private PlayerStyle() {}

  static int dp(Context context, int value) {
    return Math.round(value * context.getResources().getDisplayMetrics().density);
  }

  static GradientDrawable surface(Context context, int color, int radius) {
    GradientDrawable shape = new GradientDrawable();
    shape.setColor(color);
    shape.setCornerRadius(dp(context, radius));
    return shape;
  }

  static Button button(Context context, String text, boolean accent) {
    Button button = new Button(context);
    button.setText(text);
    button.setAllCaps(false);
    button.setTextSize(15);
    button.setTextColor(accent ? ACCENT : INK);
    button.setStateListAnimator(null);
    button.setMinWidth(0);
    button.setMinimumWidth(0);
    button.setPadding(dp(context, 4), 0, dp(context, 4), 0);
    button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x33ffffff),
        surface(context, accent ? TONAL : CONTROL, 16), null));
    return button;
  }
}
