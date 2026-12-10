package com.muyang.tvguard;

import android.content.Context;
import android.util.AttributeSet;
import android.view.View;
import android.widget.ScrollView;

/**
 * ScrollView normally scrolls a focused child only far enough to put its bottom
 * on the viewport edge. On TVs that leaves the focus ring and the lower part of
 * the button clipped. Add a bottom margin after focus scrolling.
 */
public final class SafeScrollView extends ScrollView {
    private final int extraBottom;

    public SafeScrollView(Context context) {
        super(context);
        extraBottom = Math.round(64 * context.getResources().getDisplayMetrics().density);
    }

    public SafeScrollView(Context context, AttributeSet attrs) {
        super(context, attrs);
        extraBottom = Math.round(64 * context.getResources().getDisplayMetrics().density);
    }

    @Override
    public void requestChildFocus(View child, View focused) {
        super.requestChildFocus(child, focused);
        if (focused == null) {
            return;
        }
        post(() -> {
            int[] focusPos = new int[2];
            int[] scrollPos = new int[2];
            focused.getLocationInWindow(focusPos);
            getLocationInWindow(scrollPos);
            int bottom = focusPos[1] - scrollPos[1] + focused.getHeight();
            int limit = getHeight() - extraBottom;
            if (bottom > limit) {
                scrollBy(0, bottom - limit);
            }
        });
    }
}
