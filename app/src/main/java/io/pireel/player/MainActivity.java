package io.pireel.player;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.VideoView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    private static final int ACCENT = 0xffc6f36a;
    private static final int PANEL = 0xff1a241e;

    private final ExecutorService network = Executors.newSingleThreadExecutor();
    private List<Clip> clips = new ArrayList<>();
    private List<Profile> profiles = new ArrayList<>();
    private Profile activeProfile;
    private SharedPreferences preferences;
    private FrameLayout stage;
    private LinearLayout status;
    private TextView message;
    private Button statusButton;
    private TextView title;
    private TextView count;
    private TextView mute;
    private TextView profileButton;
    private LinearLayout header;
    private LinearLayout footer;
    private SeekBar progress;
    private VideoView video;
    private android.media.MediaPlayer player;
    private String server;
    private int index;
    private int request;
    private int position;
    private boolean scrubbing;
    private boolean seeking;
    private boolean muted;
    private boolean foreground;
    private boolean paused;
    private boolean editingServer;
    private float downX;
    private float downY;

    private static final class Profile {
        final String id;
        final String name;

        Profile(String id, String name) {
            if (!id.isEmpty() && !id.matches("[a-z0-9_-]+")) {
                throw new IllegalArgumentException("Invalid profile ID");
            }
            this.id = id;
            this.name = name;
        }

        String catalogPath() {
            return id.isEmpty() ? "/api/clips" : "/api/profiles/" + id + "/clips";
        }

        String mediaPath(String clipId) {
            return "/media/" + (id.isEmpty() ? "" : id + "/") + clipId;
        }
    }

    private static final class Clip {
        final String id;
        final String title;

        Clip(JSONObject data) throws Exception {
            id = data.getString("id");
            title = data.getString("title");
            if (!id.matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException("Invalid clip ID");
            }
        }
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().setStatusBarColor(0xff101612);
        getWindow().setNavigationBarColor(0xff101612);
        preferences = getSharedPreferences("settings", MODE_PRIVATE);
        server = preferences.getString("server", "");
        muted = preferences.getBoolean("muted", false);
        buildScreen();
        if (server.isEmpty()) {
            showStatus("Connect to your Raspberry Pi to play your clips.",
                    "Connect server", this::editServer);
        } else {
            loadFeed(false);
        }
    }

    private void buildScreen() {
        FrameLayout screen = new FrameLayout(this);
        screen.setBackgroundColor(0xff101612);
        stage = new FrameLayout(this);
        screen.addView(stage, new FrameLayout.LayoutParams(-1, -1));

        View touch = new View(this);
        touch.setOnClickListener(v -> togglePlayback());
        touch.setContentDescription("Play or pause clip");
        touch.setOnTouchListener((v, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = event.getX();
                    downY = event.getY();
                    return true;
                case MotionEvent.ACTION_UP:
                    float dy = event.getY() - downY;
                    float dx = event.getX() - downX;
                    if (Math.abs(dy) > dp(54) && Math.abs(dy) > Math.abs(dx)) {
                        move(dy < 0 ? 1 : -1);
                    } else if (Math.abs(dy) < dp(16) && Math.abs(dx) < dp(16)) {
                        v.performClick();
                    }
                    return true;
                default:
                    return true;
            }
        });
        screen.addView(touch, new FrameLayout.LayoutParams(-1, -1));

        header = new LinearLayout(this);
        header.setOnTouchListener((v, event) -> true);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xde101612, Color.TRANSPARENT}));
        TextView wordmark = label("PI REEL", 20, ACCENT, true);
        wordmark.setLetterSpacing(0.13f);
        header.addView(wordmark, new LinearLayout.LayoutParams(0, -2, 1));
        profileButton = chip("Profiles", this::chooseProfile);
        profileButton.setVisibility(View.GONE);
        header.addView(profileButton);
        header.addView(chip("Server", this::editServer));
        screen.addView(header, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));

        footer = new LinearLayout(this);
        footer.setOnTouchListener((v, event) -> true);
        footer.setOrientation(LinearLayout.VERTICAL);
        footer.setBackground(new GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP,
                new int[]{0xf2101612, Color.TRANSPARENT}));
        count = label("", 13, ACCENT, true);
        footer.addView(count);
        title = label("", 24, Color.WHITE, true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        footer.addView(title);
        progress = new SeekBar(this);
        progress.setContentDescription("Seek within clip");
        progress.setEnabled(false);
        progress.setProgressTintList(ColorStateList.valueOf(ACCENT));
        progress.setThumbTintList(ColorStateList.valueOf(ACCENT));
        progress.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onStartTrackingTouch(SeekBar bar) {
                scrubbing = true;
            }

            @Override public void onStopTrackingTouch(SeekBar bar) {
                scrubbing = false;
                seekTo(bar.getProgress());
            }

            @Override public void onProgressChanged(SeekBar bar, int value, boolean fromUser) {
                if (fromUser && !scrubbing) seekTo(value);
            }
        });
        footer.addView(progress, new LinearLayout.LayoutParams(-1, dp(40)));
        LinearLayout controls = new LinearLayout(this);
        controls.addView(chip("Previous", () -> move(-1)));
        controls.addView(chip("Next", () -> move(1)));
        controls.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
        mute = chip(muted ? "Unmute" : "Mute", this::toggleMute);
        controls.addView(mute);
        footer.addView(controls, new LinearLayout.LayoutParams(-1, -2));
        screen.addView(footer, new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM));

        status = new LinearLayout(this);
        status.setOrientation(LinearLayout.VERTICAL);
        status.setOnTouchListener((v, event) -> true);
        status.setGravity(Gravity.CENTER);
        status.setPadding(dp(22), dp(18), dp(22), dp(18));
        status.setBackground(background(PANEL));
        message = label("", 17, Color.WHITE, false);
        message.setGravity(Gravity.CENTER);
        status.addView(message);
        statusButton = new Button(this);
        statusButton.setTextColor(ACCENT);
        status.addView(statusButton);
        FrameLayout.LayoutParams card = new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER);
        card.setMargins(dp(36), 0, dp(36), 0);
        screen.addView(status, card);
        setContentView(screen);
        updateLayout(getResources().getConfiguration());
        progress.postDelayed(new Runnable() {
            @Override public void run() {
                if (isDestroyed()) return;
                if (foreground && player != null && !scrubbing && !seeking) {
                    position = video.getCurrentPosition();
                    progress.setProgress(position);
                }
                progress.postDelayed(this, 250);
            }
        }, 250);
    }

    @Override public void onConfigurationChanged(Configuration configuration) {
        super.onConfigurationChanged(configuration);
        updateLayout(configuration);
    }

    private void updateLayout(Configuration configuration) {
        boolean landscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE;
        header.setPadding(dp(18), dp(landscape ? 0 : 12), dp(18), dp(landscape ? 4 : 22));
        footer.setPadding(dp(18), dp(landscape ? 6 : 36), dp(18), dp(landscape ? 0 : 16));
        title.setMaxLines(landscape ? 1 : 2);
    }

    private void seekTo(int milliseconds) {
        if (player == null || !progress.isEnabled()) return;
        position = milliseconds;
        seeking = true;
        video.seekTo(milliseconds);
    }

    private TextView label(String value, int size, int color, boolean bold) {
        TextView text = new TextView(this);
        text.setText(value);
        text.setTextSize(size);
        text.setTextColor(color);
        if (bold) text.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return text;
    }

    private TextView chip(String value, Runnable action) {
        TextView text = label(value, 14, Color.WHITE, true);
        text.setGravity(Gravity.CENTER);
        text.setMinHeight(dp(48));
        text.setPadding(dp(14), 0, dp(14), 0);
        text.setBackground(background(0xda27332a));
        LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams(-2, -2);
        layout.setMarginEnd(dp(6));
        text.setLayoutParams(layout);
        text.setOnClickListener(v -> action.run());
        text.setFocusable(true);
        return text;
    }

    private GradientDrawable background(int color) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(18));
        return shape;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void showStatus(String text, String button, Runnable action) {
        message.setText(text);
        status.setVisibility(View.VISIBLE);
        statusButton.setVisibility(action == null ? View.GONE : View.VISIBLE);
        statusButton.setText(button);
        statusButton.setOnClickListener(action == null ? null : v -> action.run());
    }

    private void chooseProfile() {
        List<Profile> choices = profiles;
        String[] names = new String[choices.size()];
        String selected = preferences.getString("profile", "");
        int checked = -1;
        for (int i = 0; i < choices.size(); i++) {
            Profile profile = choices.get(i);
            names[i] = profile.name;
            if (profile.id.equals(selected)) checked = i;
        }
        new AlertDialog.Builder(this).setTitle("Choose a profile")
                .setSingleChoiceItems(names, checked, (dialog, index) -> {
                    Profile profile = choices.get(index);
                    dialog.dismiss();
                    if (!profile.id.equals(selected)) {
                        preferences.edit().putString("profile", profile.id).apply();
                        loadFeed(false);
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void editServer() {
        editingServer = true;
        if (video != null) video.pause();
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        input.setHint("http://raspberrypi.local:8787");
        input.setText(server);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("Raspberry Pi server")
                .setView(input).setNegativeButton("Cancel", null)
                .setPositiveButton("Connect", null).create();
        dialog.setOnDismissListener(d -> {
            editingServer = false;
            if (foreground && !paused && video != null) video.start();
        });
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                .setOnClickListener(v -> {
                    String previousServer = server;
                    String value = input.getText().toString().trim();
                    try {
                        URI uri = URI.create(value);
                        String path = uri.getPath();
                        if (!("http".equalsIgnoreCase(uri.getScheme())
                                || "https".equalsIgnoreCase(uri.getScheme()))
                                || uri.getHost() == null || uri.getUserInfo() != null
                                || uri.getFragment() != null || uri.getQuery() != null
                                || (path != null && !path.replace("/", "").isEmpty())
                                || uri.getPort() > 65535 || uri.getPort() == 0) {
                            throw new IllegalArgumentException();
                        }
                        server = value.replaceAll("/+$", "");
                    } catch (IllegalArgumentException error) {
                        input.setError("Enter an HTTP or HTTPS address with an optional port.");
                        return;
                    }
                    SharedPreferences.Editor settings = preferences.edit().putString("server", server);
                    if (!server.equals(previousServer)) {
                        settings.remove("profile");
                        profiles = new ArrayList<>();
                        profileButton.setVisibility(View.GONE);
                    }
                    settings.apply();
                    loadFeed(false);
                    dialog.dismiss();
                }));
        dialog.show();
    }

    private void loadFeed(boolean newCycle) {
        String previousId = newCycle && !clips.isEmpty() ? clips.get(index).id : "";
        clips = new ArrayList<>();
        releaseVideo();
        title.setText("");
        count.setText("");
        progress.setProgress(0);
        showStatus("Loading your clips…", null, null);
        int generation = ++request;
        String address = server;
        String selected = preferences.getString("profile", "");
        network.execute(() -> {
            try {
                List<Profile> available = fetchProfiles(address);
                Profile profile = findProfile(available, selected);
                runOnUiThread(() -> {
                    if (isDestroyed() || request != generation) return;
                    profiles = available;
                    profileButton.setVisibility(profiles.size() > 1 ? View.VISIBLE : View.GONE);
                    preferences.edit().putString("profile", profile.id).apply();
                });
                List<Clip> loaded = fetchClips(address, profile);
                if (loaded.size() > 1 && loaded.get(0).id.equals(previousId)) {
                    java.util.Collections.swap(loaded, 0, 1);
                }
                runOnUiThread(() -> {
                    if (isDestroyed() || request != generation) return;
                    activeProfile = profile;
                    clips = loaded;
                    index = 0;
                    if (clips.isEmpty()) {
                        showStatus(profile.name + " has no supported clips.",
                                "Reload", () -> loadFeed(false));
                    } else {
                        playClip();
                    }
                });
            } catch (Exception error) {
                runOnUiThread(() -> {
                    if (isDestroyed() || request != generation) return;
                    showStatus("Couldn’t load the clip library. Check the server and Wi-Fi.",
                            "Retry", () -> loadFeed(false));
                });
            }
        });
    }

    private List<Profile> fetchProfiles(String address) throws Exception {
        JSONArray json = fetchJson(address + "/api/profiles", true);
        List<Profile> result = new ArrayList<>();
        if (json == null) {
            result.add(new Profile("", "Library"));
        } else {
            for (int i = 0; i < json.length(); i++) {
                JSONObject data = json.getJSONObject(i);
                result.add(new Profile(data.getString("id"), data.getString("name")));
            }
            if (result.isEmpty()) throw new IllegalArgumentException("No server profiles");
        }
        return result;
    }

    private Profile findProfile(List<Profile> available, String selected) {
        for (Profile profile : available) {
            if (profile.id.equals(selected)) return profile;
        }
        return available.get(0);
    }

    private List<Clip> fetchClips(String address, Profile profile) throws Exception {
        JSONArray json = fetchJson(address + profile.catalogPath(), false);
        List<Clip> result = new ArrayList<>(json.length());
        for (int i = 0; i < json.length(); i++) result.add(new Clip(json.getJSONObject(i)));
        return result;
    }

    private JSONArray fetchJson(String address, boolean allowMissing) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) URI.create(address).toURL().openConnection();
        connection.setConnectTimeout(6000);
        connection.setReadTimeout(10000);
        try {
            if (allowMissing && connection.getResponseCode() == 404) return null;
            try (InputStream input = connection.getInputStream();
                 ByteArrayOutputStream data = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192];
                int length;
                while ((length = input.read(buffer)) != -1) data.write(buffer, 0, length);
                return new JSONArray(data.toString("UTF-8"));
            }
        } finally {
            connection.disconnect();
        }
    }

    private void playClip() {
        releaseVideo();
        paused = false;
        position = 0;
        Clip clip = clips.get(index);
        title.setText(clip.title);
        String positionLabel = (index + 1) + " / " + clips.size();
        count.setText(profiles.size() > 1 ? activeProfile.name + " · " + positionLabel : positionLabel);
        progress.setProgress(0);
        showStatus("Opening clip…", null, null);
        VideoView next = new VideoView(this);
        video = next;
        stage.addView(next, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        next.setOnPreparedListener(ready -> {
            if (video != next) return;
            player = ready;
            applyVolume();
            ready.setLooping(true);
            int duration = next.getDuration();
            progress.setMax(Math.max(0, duration));
            progress.setEnabled(duration > 0 && (next.canSeekBackward() || next.canSeekForward()));
            progress.setProgress(position);
            ready.setOnSeekCompleteListener(completed -> {
                if (player == completed) seeking = false;
            });
            if (position > 0) seekTo(position);
            if (paused) {
                showStatus("Paused", "Resume", this::togglePlayback);
            } else {
                status.setVisibility(View.GONE);
                if (foreground && !editingServer) next.start();
            }
        });
        next.setOnErrorListener((failed, what, extra) -> {
            if (video == next) {
                releaseVideo();
                showStatus("This clip couldn’t play.", "Retry clip", this::playClip);
            }
            return true;
        });
        next.setVideoURI(Uri.parse(server + activeProfile.mediaPath(clip.id)));
    }

    private void move(int direction) {
        if (clips.isEmpty()) return;
        int target = index + direction;
        if (target >= clips.size()) {
            loadFeed(true);
        } else if (target >= 0) {
            index = target;
            playClip();
        }
    }

    private void togglePlayback() {
        if (video == null || player == null || editingServer) return;
        paused = !paused;
        if (paused) {
            video.pause();
            showStatus("Paused", "Resume", this::togglePlayback);
        } else {
            status.setVisibility(View.GONE);
            if (foreground) video.start();
        }
    }

    private void toggleMute() {
        muted = !muted;
        preferences.edit().putBoolean("muted", muted).apply();
        mute.setText(muted ? "Unmute" : "Mute");
        applyVolume();
    }

    private void applyVolume() {
        if (player != null) player.setVolume(muted ? 0f : 1f, muted ? 0f : 1f);
    }

    private void releaseVideo() {
        VideoView old = video;
        video = null;
        player = null;
        scrubbing = false;
        seeking = false;
        progress.setEnabled(false);
        if (old != null) {
            old.stopPlayback();
            stage.removeView(old);
        }
    }

    @Override protected void onResume() {
        super.onResume();
        foreground = true;
        if (video != null && player != null && !paused && !editingServer) video.start();
    }

    @Override protected void onPause() {
        foreground = false;
        if (video != null) {
            if (player != null && !seeking) position = video.getCurrentPosition();
            video.pause();
        }
        super.onPause();
    }

    @Override protected void onStop() {
        // VideoView releases its MediaPlayer when its surface disappears.
        player = null;
        super.onStop();
    }

    @Override protected void onDestroy() {
        releaseVideo();
        network.shutdownNow();
        super.onDestroy();
    }
}
