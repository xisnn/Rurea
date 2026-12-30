package com.dshpocket.agent;

import android.app.Activity;
import android.content.Intent;
import android.graphics.*;
import android.os.Bundle;
import android.util.Log;
import android.view.*;
import android.widget.FrameLayout;

/** Every button here is painted, so the accessibility tree says nothing about any of them. */
public final class PointTapPage extends Activity {
    static final int[][] AREAS = {
        {600, 1900, 1000, 2030}, {60, 300, 1020, 430}, {60, 600, 1020, 730}, {60, 900, 220, 1060}, {60, 1200, 1020, 1330}, {60, 1900, 460, 2030},
    };
    static final String[] LABELS = {"去付款", "立即支付 ¥9.90", "开始游戏", "", "确认购买", "商品详情"};
    static final int[] COLORS = {0xFFFF5000, 0xFFE02020, 0xFF2D6BFF, 0xFF888888, 0xFF07C160, 0xFFF2F2F2};

    static void paint(Canvas canvas, Paint paint, RectF box, int color, String label) {
        paint.setColor(color); canvas.drawRoundRect(box, 60, 60, paint);
        paint.setColor(color == 0xFFF2F2F2 ? 0xFF333333 : Color.WHITE);
        if (label.isEmpty()) { canvas.drawCircle(box.centerX(), box.centerY(), 36, paint); return; }
        paint.setTextSize(46); paint.setTextAlign(Paint.Align.CENTER);
        canvas.drawText(label, box.centerX(), box.centerY() + 16, paint);
    }

    /** The words on the last button can change while an approval is open. */
    private String gift = "签到领奖";
    private View giftButton;

    @Override protected void onNewIntent(Intent intent) { gift = intent.getStringExtra("gift"); giftButton.invalidate(); }

    private View painted(int color, String label, String name) {
        View view = new View(this) {
            final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            @Override protected void onDraw(Canvas canvas) { paint(canvas, paint, new RectF(0, 0, getWidth(), getHeight()), color, label == null ? gift : label); }
        };
        view.setOnClickListener(v -> Log.i("PointTapPage", "HIT " + name));
        return view;
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        FrameLayout root = new FrameLayout(this);
        root.addView(new View(this) {
            final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            @Override protected void onDraw(Canvas canvas) {
                canvas.drawColor(Color.WHITE);
                int[] at = new int[2]; getLocationOnScreen(at); canvas.translate(-at[0], -at[1]);
                for (int i = 0; i < AREAS.length; i++) paint(canvas, paint, new RectF(AREAS[i][0], AREAS[i][1], AREAS[i][2], AREAS[i][3]), COLORS[i], LABELS[i]);
            }
            @Override public boolean onTouchEvent(MotionEvent event) {
                if (event.getAction() == MotionEvent.ACTION_UP) Log.i("PointTapPage", "HIT canvas " + (int) event.getRawX() + "," + (int) event.getRawY());
                return true;
            }
        });
        FrameLayout.LayoutParams pay = new FrameLayout.LayoutParams(400, 130); pay.leftMargin = 60; pay.topMargin = 1500;
        FrameLayout.LayoutParams icon = new FrameLayout.LayoutParams(160, 160); icon.leftMargin = 700; icon.topMargin = 1500;
        root.addView(painted(0xFFFF5000, "提交并付款", "picture-pay"), pay);
        root.addView(painted(0xFF888888, "", "picture-icon"), icon);
        FrameLayout.LayoutParams present = new FrameLayout.LayoutParams(400, 130); present.leftMargin = 60; present.topMargin = 1700;
        root.addView(giftButton = painted(0xFF2D6BFF, null, "gift"), present);
        setContentView(root);
    }
}
