package org.javpilot.mobile;

import android.content.Context;
import android.graphics.Color;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.FrameLayout;
import android.widget.TextView;
import androidx.media3.common.Player;
import androidx.media3.ui.PlayerView;
import java.util.Locale;

@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
final class SwipeSeekLayout extends FrameLayout {
  private final PlayerView video;
  private final TextView preview;
  private final int slop;
  private float downX, downY;
  private boolean candidate, dragging;
  private long origin, duration;

  SwipeSeekLayout(Context context, PlayerView video) {
    super(context);
    this.video = video;
    slop = ViewConfiguration.get(context).getScaledTouchSlop();
    addView(video, new LayoutParams(-1, -1));
    preview = new TextView(context);
    preview.setTextColor(Color.WHITE);
    preview.setTextSize(20);
    int horizontal = PlayerStyle.dp(context, 18), vertical = PlayerStyle.dp(context, 8);
    preview.setPadding(horizontal, vertical, horizontal, vertical);
    preview.setBackground(PlayerStyle.surface(context, 0xe6242426, 20));
    preview.setVisibility(View.GONE);
    addView(preview, new LayoutParams(-2, -2, Gravity.CENTER));
  }

  @Override public boolean onInterceptTouchEvent(MotionEvent e) {
    Player player = video.getPlayer();
    switch (e.getActionMasked()) {
      case MotionEvent.ACTION_DOWN:
        downX = e.getX();
        downY = e.getY();
        // Let the player's time bar handle touches starting in the bottom control strip.
        candidate = player != null && player.isCurrentMediaItemSeekable() && player.getDuration() > 0
            && (!video.isControllerFullyVisible() || downY < getHeight() - 80 * getResources().getDisplayMetrics().density);
        dragging = false;
        break;
      case MotionEvent.ACTION_MOVE:
        if (!candidate || player == null) break;
        float dx = Math.abs(e.getX() - downX), dy = Math.abs(e.getY() - downY);
        if (dy > slop && dy > dx) candidate = false;
        if (dx > slop && dx > dy * 1.3f) {
          duration = player.getDuration();
          origin = player.getCurrentPosition();
          dragging = true;
          showTarget(e.getX());
          return true;
        }
        break;
      case MotionEvent.ACTION_POINTER_DOWN:
      case MotionEvent.ACTION_CANCEL:
      case MotionEvent.ACTION_UP:
        candidate = false;
        break;
      default: break;
    }
    return false;
  }

  static long target(long start, long length, float fraction) {
    long offset = Math.round((double) fraction * Math.min(length, 120_000L));
    return Math.max(0, Math.min(length, start + offset));
  }

  private long showTarget(float x) {
    long value = target(origin, duration, (x - downX) / Math.max(1, getWidth()));
    long seconds = value / 1000;
    preview.setText(String.format(Locale.ROOT, "%d:%02d  (%+d 秒)", seconds / 60,
        seconds % 60, Math.round((value - origin) / 1000.0)));
    preview.setVisibility(View.VISIBLE);
    return value;
  }

  @Override public boolean onTouchEvent(MotionEvent e) {
    if (!dragging) return super.onTouchEvent(e);
    switch (e.getActionMasked()) {
      case MotionEvent.ACTION_MOVE:
        showTarget(e.getX());
        break;
      case MotionEvent.ACTION_UP:
        Player player = video.getPlayer();
        if (player != null && player.isCurrentMediaItemSeekable()) player.seekTo(showTarget(e.getX()));
        // Fall through to clear the preview after committing the user's seek.
      case MotionEvent.ACTION_POINTER_DOWN:
      case MotionEvent.ACTION_CANCEL:
        dragging = false;
        preview.setVisibility(View.GONE);
        break;
      default: break;
    }
    return true;
  }
}
