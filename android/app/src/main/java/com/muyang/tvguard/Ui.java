package com.muyang.tvguard;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Programmatic TV-friendly view helpers; no AppCompat/Material dependency required. */
public final class Ui {
    public static final int BG = 0xff07111f;
    public static final int CARD = 0xff0f2032;
    public static final int CARD_STROKE = 0xff22374b;
    public static final int GOLD = 0xffe9b96b;
    public static final int TEXT = 0xfff2f6fa;
    public static final int MUTED = 0xff93a7bb;
    public static final int FAINT = 0xff6c8196;
    public static final int RED = 0xffff8b7a;
    public static final int GREEN = 0xff70d7a1;

    private Ui() {
    }

    public static int dp(Context context, float dp) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp,
                context.getResources().getDisplayMetrics()));
    }

    public static GradientDrawable rounded(int fill, int stroke, float radiusDp, Context context) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(fill);
        drawable.setCornerRadius(dp(context, radiusDp));
        if (stroke != 0) {
            drawable.setStroke(dp(context, 1.4f), stroke);
        }
        return drawable;
    }

    public static GradientDrawable background(Context context) {
        GradientDrawable d = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{0xff07111f, 0xff0b1b2d, 0xff081522});
        return d;
    }

    public static LinearLayout vertical(Context context) {
        LinearLayout layout = new LinearLayout(context);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    public static LinearLayout horizontal(Context context) {
        LinearLayout layout = new LinearLayout(context);
        layout.setOrientation(LinearLayout.HORIZONTAL);
        layout.setGravity(Gravity.CENTER_VERTICAL);
        return layout;
    }

    public static LinearLayout card(Context context) {
        LinearLayout card = vertical(context);
        // Extra bottom space for TV overscan and the last button/focus ring.
        card.setPadding(dp(context, 26), dp(context, 22), dp(context, 26), dp(context, 48));
        card.setClipChildren(false);
        card.setClipToPadding(false);
        card.setBackground(rounded(CARD, CARD_STROKE, 16, context));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(context, 18);
        card.setLayoutParams(lp);
        return card;
    }

    public static TextView text(Context context, String value, float sizeSp, int color, boolean bold) {
        TextView view = new TextView(context);
        view.setText(value);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp);
        view.setTextColor(color);
        view.setTypeface(Typeface.create("sans-serif", bold ? Typeface.BOLD : Typeface.NORMAL));
        view.setLineSpacing(dp(context, 4), 1f);
        return view;
    }

    public static TextView sectionTitle(Context context, String value) {
        TextView view = text(context, value, 21, TEXT, true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(context, 10);
        view.setLayoutParams(lp);
        return view;
    }

    public static TextView label(Context context, String value) {
        TextView view = text(context, value, 15, MUTED, false);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(context, 12);
        view.setLayoutParams(lp);
        return view;
    }

    public static TextView hint(Context context, String value) {
        TextView view = text(context, value, 13, FAINT, false);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(context, 8);
        view.setLayoutParams(lp);
        return view;
    }

    public static Button button(Context context, String label, boolean primary) {
        Button button = new Button(context);
        button.setText(label);
        button.setAllCaps(false);
        button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        button.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        button.setGravity(Gravity.CENTER);
        button.setMinHeight(dp(context, 48));
        button.setMinimumHeight(dp(context, 48));
        button.setPadding(dp(context, 20), dp(context, 8), dp(context, 20), dp(context, 8));
        button.setFocusable(true);
        button.setFocusableInTouchMode(true);
        button.setBackground(buttonBackground(context, primary));
        button.setTextColor(primary ? 0xff182130 : TEXT);
        button.setStateListAnimator(null);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(context, 50));
        lp.rightMargin = dp(context, 12);
        lp.topMargin = dp(context, 8);
        button.setLayoutParams(lp);
        return button;
    }

    private static StateListDrawable buttonBackground(Context context, boolean primary) {
        StateListDrawable states = new StateListDrawable();
        if (primary) {
            states.addState(new int[]{android.R.attr.state_focused},
                    rounded(0xffffd893, 0xffffe7bb, 12, context));
            states.addState(new int[]{android.R.attr.state_pressed},
                    rounded(0xffffd893, 0xffffe7bb, 12, context));
            states.addState(new int[]{}, rounded(GOLD, 0, 12, context));
        } else {
            states.addState(new int[]{android.R.attr.state_focused},
                    rounded(0xff234563, GOLD, 12, context));
            states.addState(new int[]{android.R.attr.state_pressed},
                    rounded(0xff234563, GOLD, 12, context));
            states.addState(new int[]{}, rounded(0xff14283b, 0xff2a4056, 12, context));
        }
        return states;
    }

    public static Button smallButton(Context context, String label) {
        Button button = button(context, label, false);
        button.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        button.setMinHeight(dp(context, 42));
        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) button.getLayoutParams();
        lp.height = dp(context, 44);
        return button;
    }

    public static EditText edit(Context context, String hint, int inputType) {
        EditText edit = new EditText(context);
        edit.setTextColor(TEXT);
        edit.setHintTextColor(0xff64798e);
        edit.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        edit.setHint(hint);
        edit.setSingleLine(true);
        edit.setInputType(inputType);
        edit.setPadding(dp(context, 16), dp(context, 12), dp(context, 16), dp(context, 12));
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[]{android.R.attr.state_focused},
                rounded(0xff14293d, GOLD, 10, context));
        states.addState(new int[]{}, rounded(0xff0c1b2b, 0xff2a4056, 10, context));
        edit.setBackground(states);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(context, 6);
        lp.bottomMargin = dp(context, 10);
        edit.setLayoutParams(lp);
        return edit;
    }

    public static EditText editUrl(Context context, String hint) {
        return edit(context, hint, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
    }

    public static EditText editPassword(Context context, String hint) {
        return edit(context, hint, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
    }

    public static EditText editNumber(Context context, String hint) {
        return edit(context, hint, InputType.TYPE_CLASS_NUMBER);
    }

    public static View spacer(Context context, int heightDp) {
        View view = new View(context);
        view.setLayoutParams(new LinearLayout.LayoutParams(1, dp(context, heightDp)));
        return view;
    }

    public static LinearLayout buttonRow(Context context, Button... buttons) {
        LinearLayout row = horizontal(context);
        row.setPadding(0, dp(context, 4), 0, dp(context, 10));
        for (Button button : buttons) {
            row.addView(button);
        }
        return row;
    }
}
