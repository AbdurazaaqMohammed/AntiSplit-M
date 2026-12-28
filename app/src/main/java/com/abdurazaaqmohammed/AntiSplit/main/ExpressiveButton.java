package com.abdurazaaqmohammed.AntiSplit.main;

import android.animation.ValueAnimator;
import android.content.Context;
import android.os.Build;
import android.provider.Settings;
import android.util.AttributeSet;
import android.view.animation.DecelerateInterpolator;

import com.google.android.material.button.MaterialButton;

/** Changes only the outline. MaterialButton retains all input and ripple handling. */
public class ExpressiveButton extends MaterialButton {
    private ValueAnimator shapeAnimator;
    private int restingRadius;
    private int pressedRadius;
    private boolean shapeReady;

    public ExpressiveButton(Context context, AttributeSet attrs) {
        super(context, attrs);
        restingRadius = getCornerRadius();
        float density = getResources().getDisplayMetrics().density;
        // Large round actions become squarer; medium square actions become rounder.
        pressedRadius = Math.round((restingRadius / density > 32 ? 28 : 32) * density);
        shapeReady = true;
    }

    @Override
    protected void drawableStateChanged() {
        super.drawableStateChanged();
        if (!shapeReady) return;
        int target = isEnabled() && isPressed() ? pressedRadius : restingRadius;
        if (shapeAnimator != null) shapeAnimator.cancel();
        if (!isEnabled() || !isAttachedToWindow() || !animationsEnabled()) {
            setCornerRadius(target);
            return;
        }
        if (getCornerRadius() == target) return;
        shapeAnimator = ValueAnimator.ofInt(getCornerRadius(), target);
        shapeAnimator.setDuration(180);
        shapeAnimator.setInterpolator(new DecelerateInterpolator());
        shapeAnimator.addUpdateListener(animation ->
                setCornerRadius((Integer) animation.getAnimatedValue()));
        shapeAnimator.start();
    }

    private boolean animationsEnabled() {
        if (Build.VERSION.SDK_INT >= 26) return ValueAnimator.areAnimatorsEnabled();
        return Settings.Global.getFloat(getContext().getContentResolver(),
                Settings.Global.ANIMATOR_DURATION_SCALE, 1f) != 0f;
    }

    @Override
    public void jumpDrawablesToCurrentState() {
        super.jumpDrawablesToCurrentState();
        if (!shapeReady) return;
        if (shapeAnimator != null) shapeAnimator.cancel();
        setCornerRadius(isEnabled() && isPressed() ? pressedRadius : restingRadius);
    }

    @Override
    protected void onDetachedFromWindow() {
        if (shapeAnimator != null) shapeAnimator.cancel();
        if (shapeReady) setCornerRadius(restingRadius);
        super.onDetachedFromWindow();
    }
}
