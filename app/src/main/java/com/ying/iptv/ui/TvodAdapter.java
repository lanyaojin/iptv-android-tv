package com.ying.iptv.ui;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.ying.iptv.R;
import com.ying.iptv.data.TvodRepository;

import java.util.ArrayList;
import java.util.List;

/** 回看节目单：节目按时间升序在上，直播行在节目下方为默认位，上翻选回看、下翻回直播；选源入口在直播行下方。 */
public class TvodAdapter extends RecyclerView.Adapter<TvodAdapter.VH> {

    public interface Listener {
        void onLive();

        void onProgram(TvodRepository.Program program);

        void onPickSource();
    }

    private final List<TvodRepository.Program> items = new ArrayList<>();
    private final Listener listener;
    private boolean showSourceEntry;
    private String liveLabel = "当前直播节目";

    public TvodAdapter(Listener listener) {
        this.listener = listener;
    }

    public void setData(List<TvodRepository.Program> programs, boolean showSourceEntry) {
        setData(programs, showSourceEntry, null);
    }

    public void setData(List<TvodRepository.Program> programs, boolean showSourceEntry,
                        String liveLabel) {
        items.clear();
        if (programs != null) items.addAll(programs);
        this.showSourceEntry = showSourceEntry;
        this.liveLabel = liveLabel == null || liveLabel.isEmpty() ? "当前直播节目" : liveLabel;
        notifyDataSetChanged();
    }

    @Override
    public int getItemCount() {
        return items.size() + 1 + (showSourceEntry ? 1 : 0);
    }

    /** 直播行位置：全部回看节目之后。 */
    public int livePosition() {
        return items.size();
    }

    @NonNull
    @Override
    public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_tvod, parent, false);
        return new VH(view);
    }

    @Override
    public void onBindViewHolder(@NonNull VH holder, int position) {
        if (position == livePosition()) {
            holder.time.setText("▶ 直播");
            holder.label.setText(liveLabel);
            holder.itemView.setOnClickListener(v -> listener.onLive());
            return;
        }
        if (showSourceEntry && position == getItemCount() - 1) {
            holder.time.setText("多源");
            holder.label.setText("选择直播源");
            holder.itemView.setOnClickListener(v -> listener.onPickSource());
            return;
        }
        TvodRepository.Program program = items.get(position);
        holder.time.setText((program.date.isEmpty() ? "" : program.date + " ") + program.start + "-" + program.end);
        holder.label.setText(program.title.isEmpty() ? "回看" : program.title);
        holder.itemView.setOnClickListener(v -> listener.onProgram(program));
    }

    static class VH extends RecyclerView.ViewHolder {
        final TextView time, label;

        VH(@NonNull View itemView) {
            super(itemView);
            time = itemView.findViewById(R.id.tvod_time);
            label = itemView.findViewById(R.id.tvod_label);
            itemView.setOnFocusChangeListener((v, hasFocus) -> {
                float scale = hasFocus ? 1.03f : 1f;
                v.animate().scaleX(scale).scaleY(scale).setDuration(120).start();
                v.setZ(hasFocus ? 10f : 0f);
            });
        }
    }
}
