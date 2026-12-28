package com.abdurazaaqmohammed.AntiSplit.main;

import android.content.Context;
import android.util.AttributeSet;
import android.view.View;
import android.widget.LinearLayout;

/** Keeps child visibility authoritative, including actions shown after saving fails. */
public class ActionBarLayout extends LinearLayout {
    public ActionBarLayout(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec);
        for (int i = 0; i < getChildCount(); i++) {
            if (getChildAt(i).getVisibility() == View.VISIBLE) return;
        }
        setMeasuredDimension(getMeasuredWidth(), 0);
    }
}
