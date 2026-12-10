package com.ying.iptv.ui;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.ying.iptv.R;
import com.ying.iptv.nas.NasBrowser;
import com.ying.iptv.nas.NasEntry;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** NAS 媒体库网格适配器：文件夹 / 影片 / .strm 三种卡片。 */
public class VodAdapter extends RecyclerView.Adapter<VodAdapter.VH> {

    public interface Listener {
        void onNasClick(NasEntry entry);
    }

    /** 由外部提供续播位置，>0 时显示「续播」角标。 */
    public interface ResumeLookup {
        long positionOf(NasEntry entry);
    }

    private final List<NasEntry> items = new ArrayList<>();
    private final Listener listener;
    private NasBrowser browser;
    private ResumeLookup resumeLookup;

    public VodAdapter(Listener listener) {
        this.listener = listener;
    }

    public void setBrowser(NasBrowser browser) {
        this.browser = browser;
        notifyDataSetChanged();
    }

    public void setResumeLookup(ResumeLookup resumeLookup) {
        this.resumeLookup = resumeLookup;
        notifyDataSetChanged();
    }

    public void setData(List<NasEntry> data) {
        items.clear();
        if (data != null) items.addAll(data);
        notifyDataSetChanged();
    }

    public int itemCount() {
        return items.size();
    }

    public NasEntry itemAt(int position) {
        return position >= 0 && position < items.size() ? items.get(position) : null;
    }

    @NonNull
    @Override
    public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_vod, parent, false);
        return new VH(view);
    }

    @Override
    public void onBindViewHolder(@NonNull VH holder, int position) {
        NasEntry item = items.get(position);
        holder.title.setText(item.title);
        holder.meta.setText(metaOf(item));

        boolean hasPoster = !item.isDir() && item.posterPath != null && !item.posterPath.isEmpty();
        holder.placeholder.setVisibility(hasPoster ? View.GONE : View.VISIBLE);
        if (hasPoster) {
            PosterLoader.load(holder.poster, browser, item.posterPath);
        } else {
            // NAS 无 poster/nfo（实测全库只有 .strm）：按片名在线刮削，
            // 文件夹卡片（影片单位）同样刮；集数文件用上级片名无从得知时按自身标题。
            PosterLoader.loadScraped(holder.poster, holder.placeholder, scrapeTitle(item));
        }

        long resume = resumeLookup == null ? 0L : resumeLookup.positionOf(item);
        if (resume > 0L) {
            holder.tag.setText(R.string.vod_resume_tag);
            holder.tag.setVisibility(View.VISIBLE);
        } else if (item.isDir()) {
            holder.tag.setText(R.string.vod_folder_tag);
            holder.tag.setVisibility(View.VISIBLE);
        } else if (item.type == NasEntry.TYPE_STRM) {
            holder.tag.setText(R.string.vod_strm_tag);
            holder.tag.setVisibility(View.VISIBLE);
        } else {
            holder.tag.setVisibility(View.GONE);
        }

        holder.itemView.setOnClickListener(v -> {
            if (listener != null) listener.onNasClick(item);
        });
    }

    private static String scrapeTitle(NasEntry item) {
        String title = item.title == null ? "" : item.title.trim();
        // 第01集/HD中字 这类集数与版本名刮不到对图，直接跳过。
        if (title.matches("第\\d+集") || title.matches("\\d{4}-\\d{2}-\\d{2}")
                || title.contains("中字") || title.contains("国语") || title.contains("粤语")) {
            return "";
        }
        return title;
    }

    private static String metaOf(NasEntry item) {
        if (item.isDir()) return "文件夹";
        if (item.type == NasEntry.TYPE_STRM) return "STRM · " + item.name;
        if (item.sizeBytes <= 0L) return item.name;
        return String.format(Locale.getDefault(), "%.1f GB · %s",
                item.sizeBytes / (1024.0 * 1024.0 * 1024.0), item.name);
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static class VH extends RecyclerView.ViewHolder {
        final TextView title, meta, tag, placeholder;
        final ImageView poster;

        VH(@NonNull View itemView) {
            super(itemView);
            title = itemView.findViewById(R.id.vod_title);
            meta = itemView.findViewById(R.id.vod_meta);
            tag = itemView.findViewById(R.id.vod_tag);
            placeholder = itemView.findViewById(R.id.vod_placeholder);
            poster = itemView.findViewById(R.id.vod_poster);
        }
    }
}
