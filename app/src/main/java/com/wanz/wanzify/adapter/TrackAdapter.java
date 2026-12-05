package com.wanz.wanzify.adapter;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.wanz.wanzify.R;
import com.wanz.wanzify.api.WanzifyApi;
import com.wanz.wanzify.model.Track;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class TrackAdapter extends RecyclerView.Adapter<TrackAdapter.Holder> {

    public interface OnTrackListener {
        void onPlayClick(int position);
        void onDownloadClick(Track track);
    }

    private final WanzifyApi api;
    private final OnTrackListener listener;
    private final List<Track> items = new ArrayList<>();
    private final Map<String, Bitmap> coverCache = new HashMap<>();
    private final ExecutorService imgExecutor = Executors.newFixedThreadPool(3);
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private int activeIndex = -1;

    public TrackAdapter(WanzifyApi api, OnTrackListener listener) {
        this.api = api;
        this.listener = listener;
    }

    public void setTracks(List<Track> list) {
        items.clear();
        if (list != null) items.addAll(list);
        notifyDataSetChanged();
    }

    public void setActiveIndex(int index) {
        int prev = activeIndex;
        activeIndex = index;
        if (prev >= 0 && prev < items.size()) notifyItemChanged(prev);
        if (activeIndex >= 0 && activeIndex < items.size()) notifyItemChanged(activeIndex);
    }

    public Track getTrack(int pos) {
        if (pos < 0 || pos >= items.size()) return null;
        return items.get(pos);
    }

    @NonNull
    @Override
    public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View v = LayoutInflater.from(parent.getContext()).inflate(R.layout.item_track, parent, false);
        return new Holder(v);
    }

    @Override
    public void onBindViewHolder(@NonNull Holder h, int position) {
        Track t = items.get(position);
        h.tvTitle.setText(t.title);
        h.tvArtist.setText(t.artist + " • " + t.album);
        h.tvDuration.setText(formatSec(t.durationSec));
        h.cardRoot.setBackgroundResource(position == activeIndex
                ? R.drawable.bg_card_active : R.drawable.bg_card);

        h.ivCover.setTag(t.id);
        Bitmap cached = coverCache.get(t.id);
        if (cached != null) {
            h.ivCover.setImageBitmap(cached);
        } else {
            h.ivCover.setImageResource(R.drawable.ic_app_icon);
            loadCover(t.id, h.ivCover);
        }

        h.cardRoot.setOnClickListener(v -> listener.onPlayClick(h.getBindingAdapterPosition()));
        h.btnDownload.setOnClickListener(v -> listener.onDownloadClick(t));
    }

    private void loadCover(String trackId, ImageView iv) {
        imgExecutor.execute(() -> {
            HttpURLConnection conn = null;
            try {
                URL url = new URL(api.getCoverUrl(trackId));
                conn = (HttpURLConnection) url.openConnection();
                conn.setConnectTimeout(5000);
                conn.setReadTimeout(5000);
                if (conn.getResponseCode() == 200) {
                    InputStream is = conn.getInputStream();
                    Bitmap bmp = BitmapFactory.decodeStream(is);
                    is.close();
                    if (bmp != null) {
                        coverCache.put(trackId, bmp);
                        mainHandler.post(() -> {
                            if (trackId.equals(iv.getTag())) {
                                iv.setImageBitmap(bmp);
                            }
                        });
                    }
                }
            } catch (Exception ignored) {
            } finally {
                if (conn != null) conn.disconnect();
            }
        });
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    private String formatSec(int sec) {
        int m = Math.max(0, sec) / 60;
        int s = Math.max(0, sec) % 60;
        return String.format(Locale.US, "%d:%02d", m, s);
    }

    static class Holder extends RecyclerView.ViewHolder {
        LinearLayout cardRoot;
        ImageView ivCover;
        TextView tvTitle, tvArtist, tvDuration;
        Button btnDownload;

        Holder(@NonNull View v) {
            super(v);
            cardRoot = v.findViewById(R.id.cardRoot);
            ivCover = v.findViewById(R.id.ivCover);
            tvTitle = v.findViewById(R.id.tvTitle);
            tvArtist = v.findViewById(R.id.tvArtist);
            tvDuration = v.findViewById(R.id.tvDuration);
            btnDownload = v.findViewById(R.id.btnDownload);
        }
    }
}
