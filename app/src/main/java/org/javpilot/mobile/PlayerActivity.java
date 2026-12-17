package org.javpilot.mobile;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.net.Uri;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.*;
import androidx.media3.common.*;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DefaultDataSource;
import androidx.media3.datasource.okhttp.OkHttpDataSource;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.media3.ui.PlayerView;
import java.util.Collections;
import java.util.HashMap;


@androidx.annotation.OptIn(markerClass = androidx.media3.common.util.UnstableApi.class)
public final class PlayerActivity extends Activity {
  private ExoPlayer player;
  private PlayerView view;
  private TextView status;
  private boolean fullscreen;
  private LinearLayout bar, controls;
  private PortraitSeekPanel seekPanel;
  private Uri subtitle;
  private long position;
  private boolean autoplay = true;
  private float speed = 1f;

  @Override
  public void onCreate(Bundle saved) {
    super.onCreate(saved);
    if (getIntent().getStringExtra("media") == null) {
      finish();
      return;
    }
    if (saved != null) {
      position = saved.getLong("pos", position);
      autoplay = saved.getBoolean("autoplay", true);
      speed = saved.getFloat("speed", 1f);
      subtitle = saved.getParcelable("subtitle");
    }
    getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    LinearLayout root = new LinearLayout(this);
    root.setOrientation(LinearLayout.VERTICAL);
    root.setBackgroundColor(PlayerStyle.CANVAS);
    getWindow().setStatusBarColor(PlayerStyle.CANVAS);
    getWindow().setNavigationBarColor(PlayerStyle.CANVAS);
    MainActivity.insets(root);
    bar = new LinearLayout(this);
    bar.setGravity(Gravity.CENTER_VERTICAL);
    bar.setPadding(dp(12), dp(6), dp(16), dp(6));
    root.addView(bar, new LinearLayout.LayoutParams(-1, -2));
    Button back = PlayerStyle.button(this, "‹", false);
    back.setTextSize(28);
    back.setContentDescription("返回");
    back.setOnClickListener(v -> finish());
    bar.addView(back, new LinearLayout.LayoutParams(dp(48), dp(48)));
    TextView title = new TextView(this);
    String name = getIntent().getStringExtra("title");
    title.setText(name == null || name.isEmpty() ? "播放器" : name);
    title.setTextSize(18);
    title.setTextColor(PlayerStyle.INK);
    title.setPadding(dp(12), 0, 0, 0);
    title.setMaxLines(2);
    title.setEllipsize(android.text.TextUtils.TruncateAt.END);
    bar.addView(title, new LinearLayout.LayoutParams(0, -2, 1));

    view = new PlayerView(this);
    root.addView(new SwipeSeekLayout(this, view), new LinearLayout.LayoutParams(-1, 0, 1));
    status = new TextView(this);
    status.setGravity(Gravity.CENTER);
    status.setTextSize(14);
    status.setTextColor(PlayerStyle.SUMMARY);
    status.setPadding(dp(16), dp(8), dp(16), dp(8));
    status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
    root.addView(status);

    seekPanel = new PortraitSeekPanel(this);
    LinearLayout.LayoutParams seekParams = new LinearLayout.LayoutParams(-1, -2);
    seekParams.setMargins(dp(12), dp(8), dp(12), 0);
    root.addView(seekPanel, seekParams);
    controls = new LinearLayout(this);
    controls.setPadding(dp(9), dp(8), dp(9), dp(10));
    root.addView(controls);
    button("字幕", v -> {
      Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT)
          .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
      startActivityForResult(pick, 12);
    });
    Button rate = button(speedLabel(speed), v -> showSpeedMenu((Button) v));
    rate.setContentDescription("播放速度 " + rate.getText());
    button("横屏", v -> setFullscreen(true));
    updateSeekPanel();
    view.setFullscreenButtonClickListener(this::setFullscreen);
    setContentView(root);
    if (saved != null && saved.getBoolean("fullscreen")) setFullscreen(true);
    if (android.os.Build.VERSION.SDK_INT >= 33)
      getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
          android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::onBackPressed);
  }

  private void setFullscreen(boolean enabled) {
    fullscreen = enabled;
    setRequestedOrientation(enabled ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        : ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
    view.setFullscreenButtonState(enabled);
    bar.setVisibility(enabled ? View.GONE : View.VISIBLE);
    controls.setVisibility(enabled ? View.GONE : View.VISIBLE);
    updateSeekPanel();
    getWindow().getDecorView().setSystemUiVisibility(enabled ? View.SYSTEM_UI_FLAG_FULLSCREEN
        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        : View.SYSTEM_UI_FLAG_VISIBLE);
  }

  private void updateSeekPanel() {
    boolean portrait = !fullscreen && getResources().getConfiguration().orientation == Configuration.ORIENTATION_PORTRAIT;
    seekPanel.show(portrait);
    view.findViewById(androidx.media3.ui.R.id.exo_progress).setVisibility(portrait ? View.GONE : View.VISIBLE);
    view.findViewById(androidx.media3.ui.R.id.exo_time).setVisibility(portrait ? View.GONE : View.VISIBLE);
  }

  @Override public void onConfigurationChanged(Configuration config) {
    super.onConfigurationChanged(config);
    updateSeekPanel();
  }

  @Override public void onBackPressed() {
    if (fullscreen) setFullscreen(false); else finish();
  }

  private int dp(int value) { return PlayerStyle.dp(this, value); }

  private static String speedLabel(float speed) {
    return (speed == (int) speed ? Integer.toString((int) speed) : Float.toString(speed)) + "×";
  }

  private void showSpeedMenu(Button rate) {
    float[] speeds = {0.75f, 1f, 1.25f, 1.5f, 2f};
    String[] labels = new String[speeds.length];
    int selected = -1;
    for (int i = 0; i < speeds.length; i++) {
      labels[i] = speedLabel(speeds[i]);
      if (speeds[i] == speed) selected = i;
    }
    android.app.AlertDialog dialog = new android.app.AlertDialog.Builder(this)
        .setTitle("播放速度")
        .setSingleChoiceItems(labels, selected, (d, index) -> {
          speed = speeds[index];
          rate.setText(labels[index]);
          rate.setContentDescription("播放速度 " + labels[index]);
          if (player != null) player.setPlaybackSpeed(speed);
          d.dismiss();
        }).create();
    dialog.show();
    dialog.getWindow().setBackgroundDrawable(PlayerStyle.surface(this, PlayerStyle.PANEL, 24));
  }

  private Button button(String text, View.OnClickListener click) {
    Button button = PlayerStyle.button(this, text, false);
    button.setOnClickListener(click);
    LinearLayout.LayoutParams cell = new LinearLayout.LayoutParams(0, dp(48), 1);
    cell.setMargins(dp(3), 0, dp(3), 0);
    controls.addView(button, cell);
    return button;
  }

  private void startPlayer() {
    if (player != null || isFinishing()) return;
    Intent i = getIntent();
    Uri uri = Uri.parse(i.getStringExtra("media"));
    DataSource.Factory data;
    MediaItem.Builder item = new MediaItem.Builder().setUri(uri);
    if ("content".equals(uri.getScheme())) {
      data = new DefaultDataSource.Factory(this);
    } else {
      Site site = Site.byId(i.getStringExtra("source"));
      String ref = i.getStringExtra("referer");
      HashMap<String, String> headers = new HashMap<>();
      // bad.news declares no-referrer and its video CDN rejects a page Referer.
      if (site != Site.BADNEWS) headers.put("Referer", ref);
      headers.put("Origin", "https://" + Uri.parse(ref).getHost());
      OkHttpDataSource.Factory http =
          new OkHttpDataSource.Factory(
              Network.streamCalls(uri.getHost(), h -> Streams.allowed(site, h, uri.getHost())))
              .setUserAgent(Network.UA)
              .setDefaultRequestProperties(headers);
      DefaultDataSource.Factory withLocalSubtitles = new DefaultDataSource.Factory(this, http);
      data =
          () ->
              new androidx.media3.datasource.ResolvingDataSource(
                  withLocalSubtitles.createDataSource(),
                  spec -> {
                    if (subtitle != null && subtitle.equals(spec.uri)) return spec;
                    if (!"https".equals(spec.uri.getScheme())
                        || !Streams.allowed(site, spec.uri.getHost(), uri.getHost()))
                      throw new java.io.IOException("播放分片来源无效");
                    return spec;
                  });
      if (site != Site.BADNEWS) item.setMimeType(MimeTypes.APPLICATION_M3U8);
    }
    if (subtitle != null) {
      String mime = subtitleType(subtitle);
      item.setSubtitleConfigurations(
          Collections.singletonList(
              new MediaItem.SubtitleConfiguration.Builder(subtitle)
                  .setMimeType(mime)
                  .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                  .build()));
    }
    DefaultMediaSourceFactory factory = new DefaultMediaSourceFactory(data);
    androidx.media3.exoplayer.source.MediaSource media = factory.createMediaSource(item.build());
    player = new ExoPlayer.Builder(this).build();
    view.setPlayer(player);
    seekPanel.bind(player);
    player.setMediaSource(media);
    player.seekTo(position);
    player.setPlaybackSpeed(speed);
    player.setPlayWhenReady(autoplay);
    status.setText("正在打开…");
    status.setOnClickListener(null);
    status.setVisibility(View.VISIBLE);
    player.addListener(
        new Player.Listener() {
          @Override
          public void onPlaybackStateChanged(int state) {
            if (state == Player.STATE_READY) {
              status.setVisibility(View.GONE);
              status.setOnClickListener(null);
            }
            if (state == Player.STATE_ENDED) {
              position = 0;
            }
          }

          @Override
          public void onPlayerError(PlaybackException e) {
            status.setVisibility(View.VISIBLE);
            status.setText("播放失败（" + e.getErrorCodeName() + "） · 点此重试");
            status.setOnClickListener(
                v -> {
                  if (player != null) player.prepare();
                });
          }
        });
    player.prepare();
  }

  private String subtitleType(Uri uri) {
    String name = MainActivity.documentName(this, uri).toLowerCase(java.util.Locale.ROOT);
    if (name.endsWith(".ass") || name.endsWith(".ssa")) return MimeTypes.TEXT_SSA;
    return name.endsWith(".vtt") ? MimeTypes.TEXT_VTT : MimeTypes.APPLICATION_SUBRIP;
  }

  private void savePosition() {
    if (player != null) {
      position =
          player.getPlaybackState() == Player.STATE_ENDED
              ? 0
              : Math.max(0, player.getCurrentPosition());
      autoplay = player.getPlayWhenReady();
    }
  }

  @Override
  protected void onStart() {
    super.onStart();
    startPlayer();
  }

  @Override
  protected void onStop() {
    release();
    super.onStop();
  }

  private void release() {
    if (player != null) {
      savePosition();
      seekPanel.bind(null);
      view.setPlayer(null);
      player.release();
      player = null;
    }
  }

  @Override
  protected void onSaveInstanceState(Bundle out) {
    savePosition();
    out.putBoolean("fullscreen", fullscreen);
    out.putLong("pos", position);
    out.putFloat("speed", speed);
    out.putBoolean("autoplay", autoplay);
    out.putParcelable("subtitle", subtitle);
    super.onSaveInstanceState(out);
  }

  @Override
  protected void onActivityResult(int req, int result, Intent data) {
    super.onActivityResult(req, result, data);
    if (req == 12 && result == RESULT_OK && data != null && data.getData() != null) {
      release();
      subtitle = data.getData();
      startPlayer();
    }
  }
}
