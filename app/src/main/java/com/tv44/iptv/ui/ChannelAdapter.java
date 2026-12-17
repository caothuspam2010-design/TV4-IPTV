package com.tv44.iptv.ui;

import android.annotation.SuppressLint;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.RecyclerView;

import com.tv44.iptv.R;
import com.tv44.iptv.epg.EpgRepository;
import com.tv44.iptv.model.Channel;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

public final class ChannelAdapter extends RecyclerView.Adapter<ChannelAdapter.ViewHolder> {

    public interface Listener {
        void onChannelClick(@NonNull Channel channel);

        void onChannelLongClick(@NonNull Channel channel);

        void onChannelFocus(@NonNull Channel channel, int position);
    }

    private final List<Channel> items = new ArrayList<>();
    private final Set<String> favoriteUrls = new HashSet<>();
    private final Listener listener;
    private final ChannelLogoLoader logoLoader;
    private final EpgRepository epgRepository;

    @Nullable
    private String activeUrl;
    private boolean showLogos = true;
    private boolean epgEnabled = true;

    public ChannelAdapter(
            @NonNull Listener listener,
            @NonNull ChannelLogoLoader logoLoader,
            @NonNull EpgRepository epgRepository) {
        this.listener = listener;
        this.logoLoader = logoLoader;
        this.epgRepository = epgRepository;
        setHasStableIds(false);
    }

    @SuppressLint("NotifyDataSetChanged")
    public void setDisplayOptions(boolean showLogos, boolean epgEnabled) {
        if (this.showLogos != showLogos || this.epgEnabled != epgEnabled) {
            this.showLogos = showLogos;
            this.epgEnabled = epgEnabled;
            notifyDataSetChanged();
        }
    }

    @SuppressLint("NotifyDataSetChanged")
    public void submitData(
            @NonNull List<Channel> channels,
            @NonNull Set<String> favorites,
            @Nullable String activeChannelUrl) {
        items.clear();
        items.addAll(channels);
        favoriteUrls.clear();
        favoriteUrls.addAll(favorites);
        activeUrl = activeChannelUrl;
        notifyDataSetChanged();
    }

    public void updateActiveChannel(
            @NonNull Set<String> favorites,
            @Nullable String activeChannelUrl) {
        int oldPos = findPositionByUrl(activeUrl);
        int newPos = findPositionByUrl(activeChannelUrl);
        boolean favsChanged = !favoriteUrls.equals(favorites);
        favoriteUrls.clear();
        favoriteUrls.addAll(favorites);
        activeUrl = activeChannelUrl;

        if (favsChanged) {
            notifyVisibleOrAll();
            return;
        }
        if (oldPos >= 0 && oldPos != newPos) {
            notifyItemChanged(oldPos);
        }
        if (newPos >= 0) {
            notifyItemChanged(newPos);
        }
    }

    @SuppressLint("NotifyDataSetChanged")
    public void notifyEpgChanged() {
        notifyDataSetChanged();
    }

    @SuppressLint("NotifyDataSetChanged")
    private void notifyVisibleOrAll() {
        notifyDataSetChanged();
    }

    @NonNull
    public List<Channel> getItems() {
        return items;
    }

    public int findPositionByUrl(@Nullable String url) {
        if (url == null || url.isEmpty()) {
            return -1;
        }
        for (int i = 0; i < items.size(); i++) {
            if (url.equals(items.get(i).url)) {
                return i;
            }
        }
        return -1;
    }

    @NonNull
    @Override
    public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        View view = LayoutInflater.from(parent.getContext())
                .inflate(R.layout.item_channel, parent, false);
        return new ViewHolder(view);
    }

    @Override
    public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
        Channel channel = items.get(position);
        holder.number.setText(String.format(Locale.US, "%03d", channel.number));
        holder.name.setText(channel.name);

        if (showLogos) {
            logoLoader.load(channel.logoUrl, holder.logo);
        } else {
            holder.logo.setTag(null);
            holder.logo.setImageDrawable(null);
            holder.logo.setVisibility(View.GONE);
        }

        String subtitle = null;
        if (epgEnabled && channel.tvgId != null) {
            EpgRepository.NowNext nn = epgRepository.getNowAndNext(
                    channel.tvgId, System.currentTimeMillis());
            if (nn != null && nn.current != null) {
                subtitle = EpgRepository.formatTimeRange(nn.current.startMs, nn.current.stopMs)
                        + " " + nn.current.title;
            }
        }
        if (subtitle == null || subtitle.isEmpty()) {
            subtitle = channel.group;
        }
        if (subtitle.isEmpty()) {
            holder.group.setVisibility(View.GONE);
        } else {
            holder.group.setVisibility(View.VISIBLE);
            holder.group.setText(subtitle);
        }

        boolean isPlaying = channel.url.equals(activeUrl);
        holder.playing.setVisibility(isPlaying ? View.VISIBLE : View.GONE);
        holder.favorite.setVisibility(favoriteUrls.contains(channel.url) ? View.VISIBLE : View.GONE);
        holder.itemView.setSelected(isPlaying);

        holder.itemView.setOnClickListener(v -> listener.onChannelClick(channel));
        holder.itemView.setOnLongClickListener(v -> {
            listener.onChannelLongClick(channel);
            return true;
        });
        holder.itemView.setOnFocusChangeListener((v, hasFocus) -> {
            if (hasFocus) {
                int adapterPos = holder.getBindingAdapterPosition();
                if (adapterPos != RecyclerView.NO_POSITION) {
                    listener.onChannelFocus(items.get(adapterPos), adapterPos);
                }
            }
        });
    }

    @Override
    public int getItemCount() {
        return items.size();
    }

    static final class ViewHolder extends RecyclerView.ViewHolder {
        final TextView number;
        final ImageView logo;
        final TextView name;
        final TextView group;
        final TextView playing;
        final TextView favorite;

        ViewHolder(@NonNull View itemView) {
            super(itemView);
            number = itemView.findViewById(R.id.channelNumber);
            logo = itemView.findViewById(R.id.channelLogo);
            name = itemView.findViewById(R.id.channelName);
            group = itemView.findViewById(R.id.channelGroup);
            playing = itemView.findViewById(R.id.channelPlaying);
            favorite = itemView.findViewById(R.id.channelFavorite);
        }
    }
}
