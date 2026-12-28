package com.abdurazaaqmohammed.AntiSplit.main;

import android.content.Context;
import android.graphics.drawable.Drawable;
import android.util.LruCache;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.ImageView;
import android.widget.TextView;

import com.abdurazaaqmohammed.AntiSplit.R;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class AppListArrayAdapter extends BaseAdapter {

    private static final int ICON_CACHE_SIZE_KB = 8 * 1024;

    private final Context context;
    private final boolean showIcon;
    private final LruCache<String, Drawable> iconCache = new LruCache<String, Drawable>(
            ICON_CACHE_SIZE_KB) {
        @Override
        protected int sizeOf(String key, Drawable value) {
            int width = Math.max(1, value.getIntrinsicWidth());
            int height = Math.max(1, value.getIntrinsicHeight());
            return Math.max(1, width * height * 4 / 1024);
        }
    };
    private final List<AppInfo> allItems = new ArrayList<>();
    private final List<AppInfo> visibleItems = new ArrayList<>();
    private String query = "";

    public AppListArrayAdapter(Context context, List<AppInfo> appInfoList, boolean showIcon) {
        this.context = context;
        this.showIcon = showIcon;
        setItems(appInfoList);
    }

    public void setItems(List<AppInfo> appInfoList) {
        allItems.clear();
        allItems.addAll(appInfoList);
        filter(query);
    }

    @Override
    public int getCount() {
        return visibleItems.size();
    }

    @Override
    public AppInfo getItem(int position) {
        return visibleItems.get(position);
    }

    @Override
    public long getItemId(int position) {
        return position;
    }

    @Override
    public View getView(int position, View convertView, ViewGroup parent) {
        View row = convertView;
        if (row == null)
            row = LayoutInflater.from(context).inflate(R.layout.list_item, parent, false);

        TextView nameView = row.findViewById(R.id.text_view);
        TextView packageView = row.findViewById(R.id.package_view);
        ImageView iconView = row.findViewById(R.id.icon_view);

        AppInfo appInfo = getItem(position);
        nameView.setText(appInfo.name);
        packageView.setText(appInfo.packageName);

        if (!showIcon) {
            iconView.setVisibility(View.GONE);
            iconView.setImageDrawable(null);
            return row;
        }

        iconView.setVisibility(View.VISIBLE);
        iconView.setImageDrawable(loadIcon(appInfo.packageName));
        return row;
    }

    private Drawable loadIcon(String packageName) {
        Drawable icon = iconCache.get(packageName);
        if (icon != null)
            return icon;
        try {
            icon = context.getPackageManager().getApplicationIcon(packageName);
            iconCache.put(packageName, icon);
        } catch (Exception ignored) {
            icon = null;
        }
        return icon;
    }

    // Sorting and filtering use the same UI-thread snapshot. A late filter result
    // must not replace the new order or point a tap at another package.
    public void filter(CharSequence constraint) {
        query = constraint.toString().trim().toLowerCase(Locale.ROOT);
        visibleItems.clear();
        for (AppInfo app : allItems) {
            if (query.isEmpty() || app.name.toLowerCase(Locale.ROOT).contains(query)
                    || app.packageName.toLowerCase(Locale.ROOT).contains(query))
                visibleItems.add(app);
        }
        notifyDataSetChanged();
    }
}
