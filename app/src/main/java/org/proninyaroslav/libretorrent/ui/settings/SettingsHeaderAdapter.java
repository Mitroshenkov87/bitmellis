/*
 * Copyright (C) 2025 Yaroslav Pronin <proninyaroslav@mail.ru>
 *
 * This file is part of LibreTorrent.
 *
 * LibreTorrent is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * LibreTorrent is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with LibreTorrent.  If not, see <http://www.gnu.org/licenses/>.
 */

package org.proninyaroslav.libretorrent.ui.settings;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.res.ColorStateList;
import android.text.TextUtils;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.preference.PreferenceGroup;
import androidx.preference.PreferenceViewHolder;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.color.MaterialColors;
import com.google.android.material.internal.ThemeEnforcement;
import com.google.android.material.shape.MaterialShapeDrawable;
import com.google.android.material.shape.ShapeAppearanceModel;

import com.mitroshenkov.bitmellis.R;
import org.proninyaroslav.libretorrent.core.utils.Utils;

@SuppressLint("RestrictedApi")
public class SettingsHeaderAdapter extends CustomPreferenceGroupAdapter {
    private boolean isSelectable = false;
    private String curOpenItemKey;

    public SettingsHeaderAdapter(@NonNull PreferenceGroup preferenceGroup) {
        super(preferenceGroup);
    }

    public void setSelectable(boolean selectable) {
        var prev = isSelectable;
        isSelectable = selectable;
        if (curOpenItemKey != null && prev != selectable) {
            var pos = getPreferenceAdapterPosition(curOpenItemKey);
            if (pos != RecyclerView.NO_POSITION) {
                notifyItemChanged(pos);
            }
        }
    }

    public void markAsOpen(String key) {
        var oldPos = curOpenItemKey == null
                ? RecyclerView.NO_POSITION
                : getPreferenceAdapterPosition(curOpenItemKey);
        var newPos = getPreferenceAdapterPosition(key);
        curOpenItemKey = key;
        if (oldPos != RecyclerView.NO_POSITION) {
            notifyItemChanged(oldPos);
        }
        notifyItemChanged(newPos);
    }

    @Override
    public void onAttachedToRecyclerView(@NonNull RecyclerView recyclerView) {
        super.onAttachedToRecyclerView(recyclerView);

        var pref = getItem(0);
        if (pref != null) {
            markAsOpen(pref.getKey());
        }
    }

    @Override
    public void onBindViewHolder(@NonNull PreferenceViewHolder holder, int position) {
        super.onBindViewHolder(holder, position);

        var context = holder.itemView.getContext();
        var item = getItem(position);

        boolean selected = item != null && isSelectable && item.getKey().equals(curOpenItemKey);
        stylizeHeader(context, holder, selected);
    }

    /*
     * BitMellis (fix13): top-level sections as dark honey cards — surface
     * container card with a thin outline (honey when open in two-pane),
     * honey icon, one-line subtitle, chevron (widget layout).
     */
    private void stylizeHeader(@NonNull Context context, @NonNull PreferenceViewHolder holder,
                               boolean selected) {
        var params = (ViewGroup.MarginLayoutParams) holder.itemView.getLayoutParams();
        params.leftMargin = Utils.dpToPx(context, 12);
        params.rightMargin = params.leftMargin;
        params.topMargin = Utils.dpToPx(context, 4);
        params.bottomMargin = params.topMargin;
        holder.itemView.setLayoutParams(params);

        try (var a = ThemeEnforcement.obtainStyledAttributes(
                context, null, R.styleable.MaterialCardView, R.attr.materialCardViewStyle, R.style.App_Components_ListItem)) {
            var background = new MaterialShapeDrawable();
            background.setTint(MaterialColors.getColor(holder.itemView,
                    selected ? R.attr.colorPrimaryContainer : R.attr.colorSurfaceContainer));
            @SuppressLint("PrivateResource")
            var shape = ShapeAppearanceModel.builder(
                            context,
                            a.getResourceId(R.styleable.MaterialCardView_shapeAppearance, 0),
                            a.getResourceId(R.styleable.MaterialCardView_shapeAppearanceOverlay, 0))
                    .build();
            background.setShapeAppearanceModel(shape);
            background.setStroke(Utils.dpToPx(context, 1), MaterialColors.getColor(holder.itemView,
                    selected ? R.attr.colorPrimary : R.attr.colorOutlineVariant));
            holder.itemView.setBackground(background);
        }

        View icon = holder.findViewById(android.R.id.icon);
        if (icon instanceof ImageView iv) {
            iv.setImageTintList(ColorStateList.valueOf(
                    MaterialColors.getColor(holder.itemView, R.attr.colorPrimary)));
        }
        View summary = holder.findViewById(android.R.id.summary);
        if (summary instanceof TextView tv) {
            tv.setMaxLines(1);
            tv.setSingleLine(true);
            tv.setEllipsize(TextUtils.TruncateAt.END);
            tv.setPadding(0, Utils.dpToPx(context, 2), 0, 0);
        }
    }
}
