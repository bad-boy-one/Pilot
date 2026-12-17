package org.javpilot.mobile;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.media3.common.Player;
import androidx.media3.ui.DefaultTimeBar;
import androidx.media3.ui.TimeBar;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
final class PortraitSeekPanel extends LinearLayout implements Player.Listener, TimeBar.OnScrubListener {
  private final TextView elapsed, remaining;
  private final DefaultTimeBar timeline;
  private final List<Button> jumps = new ArrayList<>(12);
  private final Runnable tick = this::refresh;
  private Player player;
  private boolean scrubbing;

  PortraitSeekPanel(Context context) {
    super(context);
    setOrientation(VERTICAL);
    setBackground(PlayerStyle.surface(context, PlayerStyle.PANEL, 16));
    setPadding(dp(12), dp(12), dp(12), dp(10));
    LinearLayout times = new LinearLayout(context);
    elapsed = clock(Gravity.START);
    remaining = clock(Gravity.END);
    times.addView(elapsed, new LayoutParams(0, -2, 1));
    times.addView(remaining, new LayoutParams(0, -2, 1));
    addView(times);
    timeline = new DefaultTimeBar(context);
    timeline.setContentDescription("播放进度");
    timeline.setPlayedColor(PlayerStyle.ACCENT);
    timeline.setScrubberColor(Color.WHITE);
    timeline.setUnplayedColor(PlayerStyle.CONTROL);
    timeline.addListener(this);
    addView(timeline, new LayoutParams(-1, dp(40)));
    addRow(new int[]{-30, -10, -5, 5, 10, 30}, false);
    addRow(new int[]{-10, -5, -1, 1, 5, 10}, true);
  }

  private int dp(int value) {
    return Math.round(value * getResources().getDisplayMetrics().density);
  }

  private TextView clock(int gravity) {
    TextView label = new TextView(getContext());
    label.setTextColor(PlayerStyle.SUMMARY);
    label.setTextSize(13);
    label.setTypeface(Typeface.MONOSPACE);
    label.setGravity(gravity);
    return label;
  }

  private void addRow(int[] offsets, boolean minutes) {
    LinearLayout row = new LinearLayout(getContext());
    for (int offset : offsets) {
      String text = (offset < 0 ? "−" : "+") + Math.abs(offset) + (minutes ? "m" : "s");
      Button b = PlayerStyle.button(getContext(), text, offset > 0);
      b.setContentDescription((offset < 0 ? "后退" : "快进") + Math.abs(offset) + (minutes ? "分钟" : "秒"));
      b.setTextSize(14);
      b.setPadding(0, 0, 0, 0);
      b.setSingleLine();
      b.setOnClickListener(v -> {
        if (canSeek()) {
          long delta = offset * (minutes ? 60_000L : 1_000L);
          player.seekTo(Math.max(0, Math.min(player.getDuration(), player.getCurrentPosition() + delta)));
          refresh();
        }
      });
      LayoutParams cell = new LayoutParams(0, dp(48), 1);
      cell.setMargins(dp(2), dp(2), dp(2), dp(2));
      row.addView(b, cell);
      jumps.add(b);
    }
    addView(row);
  }

  void bind(Player next) {
    if (player != null) player.removeListener(this);
    player = next;
    scrubbing = false;
    if (player != null) player.addListener(this);
    refresh();
  }

  private boolean canSeek() {
    return player != null && player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
        && player.isCurrentMediaItemSeekable() && player.getDuration() > 0;
  }

  private static String time(long ms) {
    long seconds = Math.max(0, ms) / 1000;
    return seconds >= 3600
        ? String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
        : String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60);
  }

  private void labels(long position, long duration) {
    elapsed.setText(time(position));
    remaining.setText(duration > 0 ? "−" + time(duration - position) : "—");
  }

  private void refresh() {
    removeCallbacks(tick);
    if (getVisibility() != View.VISIBLE) return;
    boolean enabled = canSeek();
    long duration = player == null ? 0 : player.getDuration();
    for (Button b : jumps) {
      b.setEnabled(enabled);
      b.setAlpha(enabled ? 1f : 0.4f);
    }
    timeline.setEnabled(enabled);
    timeline.setDuration(duration);
    if (!scrubbing) {
      long pos = player == null ? 0 : player.getCurrentPosition();
      timeline.setPosition(pos);
      labels(pos, duration);
    }
    if (player != null && player.isPlaying() && !scrubbing) postDelayed(tick, 500);
  }

  void show(boolean visible) {
    setVisibility(visible ? View.VISIBLE : View.GONE);
    refresh();
  }

  @Override public void onEvents(Player player, Player.Events events) { refresh(); }
  @Override public void onScrubStart(TimeBar bar, long pos) {
    scrubbing = true;
    removeCallbacks(tick);
    if (canSeek()) labels(pos, player.getDuration());
  }
  @Override public void onScrubMove(TimeBar bar, long pos) {
    if (canSeek()) labels(pos, player.getDuration());
  }
  @Override public void onScrubStop(TimeBar bar, long pos, boolean canceled) {
    scrubbing = false;
    if (!canceled && canSeek()) player.seekTo(pos);
    refresh();
  }
}
