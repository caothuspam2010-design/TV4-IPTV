package com.tv44.iptv.ui;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.tv44.iptv.R;

import java.util.ArrayList;
import java.util.List;

public final class GroupAdapter extends RecyclerView.Adapter<GroupAdapter.ViewHolder> {

    public static final class GroupItem {
        @NonNull
        public final String id;
        @NonNull
        public final String label;

        public GroupItem(@NonNull String id, @NonNull String label) {
            this.id = id;
            this.label = label;
        }
    }

    public interface Listener {
        void onGroupSelected(@NonNull GroupItem group);
    }

    private final List<GroupItem> items = new ArrayList<>();
    private final Listener listener;
    @NonNull
    private String selectedId = "";

    public GroupAdapter(@NonNull Listener listener) {
        this.listener = listener;
    }

    public void submitGroups(@NonNull List<GroupItem> groups, @NonNull String selectedGroupId) {
        items.clear();
        items.addAll(groups);
        selectedId = selectedGroupId;
        notifyDataSetChanged();
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_group, parent, false);
        return new ViewHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        GroupItem item = items.get(position);
        holder.label.setText(item.label);
        holder.itemView.setSelected(item.id.equals(selectedId));
        holder.itemView.setOnClickListener(v -> listener.onGroupSelected(item));
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static final class ViewHolder extends RecyclerView.ViewHolder {
        final TextView label;

        ViewHolder(@NonNull View itemView) {
            super(itemView);
            label = itemView.findViewById(R.id.groupChipText);
        }
    }
}
