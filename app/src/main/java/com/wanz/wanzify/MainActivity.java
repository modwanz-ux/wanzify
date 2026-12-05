package com.wanz.wanzify;

import android.app.AlertDialog;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.wanz.wanzify.adapter.TrackAdapter;
import com.wanz.wanzify.api.WanzifyApi;
import com.wanz.wanzify.model.Track;

import java.io.File;
import java.util.List;
import java.util.Locale;

public class MainActivity extends AppCompatActivity {

    private WanzifyApi api;
    private TrackAdapter adapter;
    private MediaPlayer mediaPlayer;
    private int currentIndex = -1;
    private boolean isPrepared = false;

    private Button btnAuth, btnServer, btnRefresh, btnPlayPause, btnPrev, btnNext;
    private EditText etSearch;
    private TextView tvEmpty, tvNowTitle, tvNowArtist, tvCurTime, tvTotTime, tvDownloadStatus;
    private LinearLayout downloadBox;
    private ProgressBar pbDownload;
    private SeekBar seekBar;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private Runnable searchRunnable;

    private final Runnable seekUpdater = new Runnable() {
        @Override
        public void run() {
            if (mediaPlayer != null && isPrepared && mediaPlayer.isPlaying()) {
                int pos = mediaPlayer.getCurrentPosition();
                int dur = mediaPlayer.getDuration();
                if (dur > 0) {
                    seekBar.setMax(dur);
                    seekBar.setProgress(pos);
                    tvCurTime.setText(formatMs(pos));
                    tvTotTime.setText(formatMs(dur));
                }
            }
            handler.postDelayed(this, 500);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        api = new WanzifyApi(this);
        initViews();
        initPlayer();
        updateAuthButton();
        loadTracks("");
    }

    private void initViews() {
        btnAuth = findViewById(R.id.btnAuth);
        btnServer = findViewById(R.id.btnServer);
        btnRefresh = findViewById(R.id.btnRefresh);
        etSearch = findViewById(R.id.etSearch);
        tvEmpty = findViewById(R.id.tvEmpty);
        downloadBox = findViewById(R.id.downloadBox);
        tvDownloadStatus = findViewById(R.id.tvDownloadStatus);
        pbDownload = findViewById(R.id.pbDownload);

        tvNowTitle = findViewById(R.id.tvNowTitle);
        tvNowArtist = findViewById(R.id.tvNowArtist);
        tvCurTime = findViewById(R.id.tvCurTime);
        tvTotTime = findViewById(R.id.tvTotTime);
        btnPlayPause = findViewById(R.id.btnPlayPause);
        btnPrev = findViewById(R.id.btnPrev);
        btnNext = findViewById(R.id.btnNext);
        seekBar = findViewById(R.id.seekBar);

        RecyclerView rv = findViewById(R.id.rvTracks);
        rv.setLayoutManager(new LinearLayoutManager(this));
        adapter = new TrackAdapter(api, new TrackAdapter.OnTrackListener() {
            @Override
            public void onPlayClick(int position) {
                playTrack(position);
            }

            @Override
            public void onDownloadClick(Track track) {
                startDownload(track);
            }
        });
        rv.setAdapter(adapter);

        btnAuth.setOnClickListener(v -> {
            if (api.getToken().isEmpty()) {
                showLoginDialog();
            } else {
                api.logout();
                updateAuthButton();
                Toast.makeText(this, "Berhasil keluar", Toast.LENGTH_SHORT).show();
            }
        });

        btnServer.setOnClickListener(v -> showServerDialog());
        btnRefresh.setOnClickListener(v -> loadTracks(etSearch.getText().toString()));

        btnPlayPause.setOnClickListener(v -> togglePlay());
        btnNext.setOnClickListener(v -> nextTrack());
        btnPrev.setOnClickListener(v -> prevTrack());

        etSearch.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override
            public void afterTextChanged(Editable s) {
                if (searchRunnable != null) handler.removeCallbacks(searchRunnable);
                searchRunnable = () -> loadTracks(s.toString());
                handler.postDelayed(searchRunnable, 300);
            }
        });

        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                if (fromUser && mediaPlayer != null && isPrepared) {
                    mediaPlayer.seekTo(progress);
                    tvCurTime.setText(formatMs(progress));
                }
            }
            @Override public void onStartTrackingTouch(SeekBar sb) {}
            @Override public void onStopTrackingTouch(SeekBar sb) {}
        });
    }

    private void initPlayer() {
        mediaPlayer = new MediaPlayer();
        mediaPlayer.setAudioAttributes(new AudioAttributes.Builder()
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .build());
        mediaPlayer.setOnPreparedListener(mp -> {
            isPrepared = true;
            mp.start();
            btnPlayPause.setText("⏸");
            tvTotTime.setText(formatMs(mp.getDuration()));
        });
        mediaPlayer.setOnCompletionListener(mp -> nextTrack());
        handler.post(seekUpdater);
    }

    private void updateAuthButton() {
        if (api.getToken().isEmpty()) {
            btnAuth.setText("Masuk");
        } else {
            btnAuth.setText(api.getUsername() + " (Keluar)");
        }
    }

    private void loadTracks(String query) {
        tvEmpty.setVisibility(View.VISIBLE);
        tvEmpty.setText("Memuat daftar lagu...");
        api.getTracks(query, new WanzifyApi.Callback<List<Track>>() {
            @Override
            public void onSuccess(List<Track> result) {
                adapter.setTracks(result);
                if (result.isEmpty()) {
                    tvEmpty.setVisibility(View.VISIBLE);
                    tvEmpty.setText("Belum ada lagu di server.");
                } else {
                    tvEmpty.setVisibility(View.GONE);
                }
            }

            @Override
            public void onError(String message) {
                tvEmpty.setVisibility(View.VISIBLE);
                tvEmpty.setText("Gagal terhubung ke " + api.getBaseUrl() + "\n(" + message + ")");
            }
        });
    }

    private void playTrack(int index) {
        Track t = adapter.getTrack(index);
        if (t == null) return;
        currentIndex = index;
        adapter.setActiveIndex(index);
        tvNowTitle.setText(t.title);
        tvNowArtist.setText(t.artist);
        isPrepared = false;

        try {
            mediaPlayer.reset();
            mediaPlayer.setDataSource(api.getStreamUrl(t.id));
            mediaPlayer.prepareAsync();
            btnPlayPause.setText("...");
        } catch (Exception e) {
            Toast.makeText(this, "Gagal memutar: " + e.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private void togglePlay() {
        if (!isPrepared) {
            if (adapter.getItemCount() > 0) playTrack(0);
            return;
        }
        if (mediaPlayer.isPlaying()) {
            mediaPlayer.pause();
            btnPlayPause.setText("▶");
        } else {
            mediaPlayer.start();
            btnPlayPause.setText("⏸");
        }
    }

    private void nextTrack() {
        int count = adapter.getItemCount();
        if (count == 0) return;
        playTrack((currentIndex + 1) % count);
    }

    private void prevTrack() {
        int count = adapter.getItemCount();
        if (count == 0) return;
        playTrack((currentIndex - 1 + count) % count);
    }

    private void startDownload(Track track) {
        downloadBox.setVisibility(View.VISIBLE);
        pbDownload.setProgress(0);
        tvDownloadStatus.setText("Menyiapkan unduhan " + track.title + "...");

        api.downloadTrack(track, new WanzifyApi.DownloadCallback() {
            @Override
            public void onProgress(long downloaded, long total, int percent) {
                pbDownload.setProgress(percent);
                String dlMB = String.format(Locale.US, "%.2f MB", downloaded / (1024.0 * 1024.0));
                String totMB = String.format(Locale.US, "%.2f MB", total / (1024.0 * 1024.0));
                tvDownloadStatus.setText("Mengunduh " + track.title + " • " + dlMB + " / " + totMB + " (" + percent + "%)");
            }

            @Override
            public void onComplete(File file) {
                downloadBox.setVisibility(View.GONE);
                Toast.makeText(MainActivity.this, "Tersimpan: " + file.getName(), Toast.LENGTH_LONG).show();
            }

            @Override
            public void onError(String message) {
                downloadBox.setVisibility(View.GONE);
                Toast.makeText(MainActivity.this, "Download gagal: " + message, Toast.LENGTH_SHORT).show();
            }
        });
    }

    private void showLoginDialog() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(48, 24, 48, 12);

        EditText etUser = new EditText(this);
        etUser.setHint("Username (contoh: admin)");
        layout.addView(etUser);

        EditText etPass = new EditText(this);
        etPass.setHint("Password");
        etPass.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD);
        layout.addView(etPass);

        new AlertDialog.Builder(this)
                .setTitle("Login Wanzify")
                .setView(layout)
                .setPositiveButton("Login", (d, w) -> {
                    String u = etUser.getText().toString().trim();
                    String p = etPass.getText().toString();
                    api.login(u, p, new WanzifyApi.Callback<String>() {
                        @Override
                        public void onSuccess(String token) {
                            updateAuthButton();
                            Toast.makeText(MainActivity.this, "Login berhasil!", Toast.LENGTH_SHORT).show();
                        }

                        @Override
                        public void onError(String message) {
                            Toast.makeText(MainActivity.this, message, Toast.LENGTH_SHORT).show();
                        }
                    });
                })
                .setNegativeButton("Batal", null)
                .show();
    }

    private void showServerDialog() {
        EditText etUrl = new EditText(this);
        etUrl.setText(api.getBaseUrl());
        etUrl.setHint("http://127.0.0.1:8080 atau https://...trycloudflare.com");
        etUrl.setPadding(48, 32, 48, 32);

        new AlertDialog.Builder(this)
                .setTitle("URL Server Wanzify")
                .setView(etUrl)
                .setPositiveButton("Simpan", (d, w) -> {
                    api.setBaseUrl(etUrl.getText().toString());
                    loadTracks(etSearch.getText().toString());
                })
                .setNegativeButton("Batal", null)
                .show();
    }

    private String formatMs(int ms) {
        int totalSec = Math.max(0, ms / 1000);
        return String.format(Locale.US, "%d:%02d", totalSec / 60, totalSec % 60);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        handler.removeCallbacks(seekUpdater);
        if (mediaPlayer != null) {
            mediaPlayer.release();
            mediaPlayer = null;
        }
    }
}
