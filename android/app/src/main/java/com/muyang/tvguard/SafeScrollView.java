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
    private final int extraTop;
    private final int extraBottom;

    public SafeScrollView(Context context) {
        super(context);
        extraTop = Math.round(96 * context.getResources().getDisplayMetrics().density);
        extraBottom = Math.round(96 * context.getResources().getDisplayMetrics().density);
    }

    public SafeScrollView(Context context, AttributeSet attrs) {
        super(context, attrs);
        extraTop = Math.round(96 * context.getResources().getDisplayMetrics().density);
        extraBottom = Math.round(96 * context.getResources().getDisplayMetrics().density);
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
            int top = focusPos[1] - scrollPos[1];
            int bottom = top + focused.getHeight();
            if (top < extraTop) {
                scrollBy(0, top - extraTop);
            }
            int bottomLimit = getHeight() - extraBottom;
            if (bottom > bottomLimit) {
                scrollBy(0, bottom - bottomLimit);
            }
        });
    }
}
