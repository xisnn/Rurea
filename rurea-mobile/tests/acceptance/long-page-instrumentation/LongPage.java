package com.dshpocket.agent;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.*;

/** Like the front page of a shop: far more labels on one screen than the model is shown. The last one is special. */
public final class LongPage extends Activity {
    @Override public void onCreate(Bundle state) { super.onCreate(state); show(getIntent()); }
    @Override protected void onNewIntent(Intent intent) { show(intent); }

    private void show(Intent intent) {
        String kind = intent.getStringExtra("kind");
        int count = intent.getIntExtra("count", 300);
        if (kind.startsWith("goods")) { goods(kind); return; }
        int columns = count > 1000 ? 30 : 10;
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(Color.WHITE);
        TextView title = new TextView(this); title.setText("page " + kind); title.setTextSize(20); title.setPadding(0, 90, 0, 0); page.addView(title);
        LinearLayout row = null;
        for (int i = 0; i < count; i++) {
            if (i % columns == 0) {
                row = new LinearLayout(this);
                page.addView(row, new LinearLayout.LayoutParams(-1, 0, 1));
            }
            TextView item = new TextView(this);
            item.setText("t" + i); item.setTextSize(6); item.setGravity(Gravity.CENTER);
            if ("long".equals(kind) && i == 5) item.setContentDescription(new String(new char[60]).replace("\0", "Mac mini "));
            row.addView("boxes".equals(kind) ? boxed(item) : item, new LinearLayout.LayoutParams(0, -1, 1));
        }
        TextView last = "secret".equals(kind) ? new EditText(this) : new TextView(this);
        last.setBackgroundColor(Color.YELLOW); last.setTextSize(16);
        if ("secret".equals(kind)) last.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        else if ("masked".equals(kind)) last.setText("账户余额 1234.56");
        else if ("final".equals(kind)) { last.setText("确认支付"); last.setOnClickListener(v -> { }); }
        else { last.setText("Mac mini 5099"); last.setOnClickListener(v -> title.setText("opened " + kind)); }
        last.setContentDescription("secret".equals(kind) ? null : last.getText());
        page.addView(last, new LinearLayout.LayoutParams(-1, 150));
        setContentView(page);
    }

    /** Search results: a row of filters that moves sideways, then the list. "goods-stubborn" only follows a finger. */
    private void goods(String kind) {
        boolean stubborn = kind.endsWith("stubborn");
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(Color.WHITE);
        page.setPadding(0, 90, 0, 0);
        TextView title = new TextView(this); title.setText("page " + kind); page.addView(title);
        LinearLayout filters = new LinearLayout(this);
        for (int i = 0; i < 20; i++) { TextView filter = new TextView(this); filter.setText("filter " + i); filter.setPadding(30, 20, 30, 20); filters.addView(filter); }
        HorizontalScrollView row = new HorizontalScrollView(this); row.addView(filters); page.addView(row);
        LinearLayout items = new LinearLayout(this); items.setOrientation(LinearLayout.VERTICAL);
        for (int i = 0; i < 120; i++) {
            LinearLayout line = new LinearLayout(this);
            for (int j = 0; j < 10; j++) {
                TextView item = new TextView(this); item.setText(j == 0 ? "goods " + i : "" + i * j); item.setTextSize(6);
                line.addView(item, new LinearLayout.LayoutParams(0, 90, 1));
            }
            items.addView(line);
        }
        ScrollView list = new ScrollView(this) {
            @Override public boolean performAccessibilityAction(int action, Bundle arguments) {
                return !stubborn && super.performAccessibilityAction(action, arguments);
            }
        };
        list.addView(items); page.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(page);
    }

    /** A shop as separate activities: front page, search box, results, product. */
    public static final class Step extends Activity {
        @Override public void onCreate(Bundle state) {
            super.onCreate(state);
            String kind = getIntent().getStringExtra("kind");
            LinearLayout page = new LinearLayout(this);
            page.setOrientation(LinearLayout.VERTICAL);
            page.setBackgroundColor(Color.WHITE);
            page.setPadding(0, 90, 0, 0);
            TextView title = new TextView(this); title.setText("step " + kind); page.addView(title);
            if ("search".equals(kind)) page.addView(new EditText(this));
            if ("results".equals(kind)) button(page, "sort").setOnClickListener(v -> title.setText("step results sorted"));
            String next = "home".equals(kind) ? "search" : "search".equals(kind) ? "results" : "results".equals(kind) ? "product" : null;
            if (next != null) button(page, "to " + next).setOnClickListener(v -> startActivity(new Intent(this, Step.class).putExtra("kind", next)));
            setContentView(page);
        }

        private Button button(LinearLayout page, String text) {
            Button button = new Button(this); button.setText(text); button.setAllCaps(false);
            page.addView(button, new LinearLayout.LayoutParams(-1, 200));
            return button;
        }
    }

    /** A shop's filters and lists: labels inside the box that is pressed, icons without words, the same button twice, a clock. */
    public static final class Choices extends Activity {
        private LinearLayout page;

        @Override public void onCreate(Bundle state) {
            super.onCreate(state);
            page = new LinearLayout(this);
            page.setOrientation(LinearLayout.VERTICAL);
            page.setBackgroundColor(Color.WHITE);
            page.setPadding(0, 90, 0, 0);
            Button title = new Button(this); title.setText("page choices"); title.setAllCaps(false); page.addView(title);
            LinearLayout pad = null;
            for (int i = 0; i < getIntent().getIntExtra("count", 0); i++) {
                if (i % 30 == 0) page.addView(pad = new LinearLayout(this));
                pad.addView(text("p" + i, 6), new LinearLayout.LayoutParams(0, 40, 1));
            }
            TextView disk = text("256GB SSD", 16);
            title.setOnClickListener(v -> { disk.setText("2TB SSD"); title.setText("page changed"); });
            row(box(disk), box(text("512GB SSD", 16)));
            CheckBox memory = new CheckBox(this); memory.setText("16GB"); row(memory);
            TextView clock = text("", 16);
            row(box(text("限时", 16), clock, text("¥6199", 16)));
            clock.post(new Runnable() { @Override public void run() {
                clock.setText("01:02:" + (10 + System.currentTimeMillis() / 1000 % 50)); clock.postDelayed(this, 1000);
            } });
            for (int i = 1; i <= 2; i++) { Button delete = new Button(this); delete.setText("删除"); row(text("地址 " + i, 16), delete); }
            ImageView call = new ImageView(this); call.setImageDrawable(new android.graphics.drawable.ColorDrawable(0xFF3377AA)); call.setOnClickListener(v -> { });
            row(text("张三", 16), call);
            setContentView(page);
        }

        private TextView text(String words, int size) { TextView view = new TextView(this); view.setText(words); view.setTextSize(size); return view; }

        private View box(View... inside) {
            LinearLayout box = new LinearLayout(this); box.setGravity(Gravity.CENTER); box.setOnClickListener(v -> { });
            for (View view : inside) box.addView(view);
            return box;
        }

        private void row(View... views) {
            LinearLayout row = new LinearLayout(this);
            for (View view : views) row.addView(view, new LinearLayout.LayoutParams(0, 150, 1));
            page.addView(row);
        }
    }

    /** A shop wraps every label in many boxes that are nodes too, but nothing to use. */
    private View boxed(View item) {
        for (int i = 0; i < 9; i++) {
            FrameLayout box = new FrameLayout(this);
            box.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
            box.addView(item);
            item = box;
        }
        return item;
    }
}
