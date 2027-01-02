package com.dshpocket.agent;

import android.app.Activity;
import android.os.Bundle;
import android.util.Log;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

/** A search box, a chat box and a box where Enter does nothing. Java, like SecondMap. */
public class EnterPage extends Activity {
    private TextView log;
    private LinearLayout page;

    /** A late toolbar: every number after it moves on by two. */
    @Override protected void onNewIntent(android.content.Intent intent) {
        for (String name : new String[] {"工具箱", "菜单"}) {
            TextView late = new TextView(this);
            late.setText(name); late.setClickable(true);
            page.addView(late, 0);
        }
    }

    private void box(LinearLayout page, String hint, int action, boolean listens) {
        EditText box = new EditText(this);
        box.setHint(hint); box.setSingleLine(true); box.setImeOptions(action);
        box.setOnEditorActionListener((view, id, event) -> {
            if (!listens) return true;
            Log.i("EnterPage", "ENTER " + hint + " " + view.getText());
            log.append("\n" + hint + " <- " + view.getText());
            view.setText("");
            return true;
        });
        page.addView(box, new LinearLayout.LayoutParams(-1, 160));
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL); page.setPadding(60, 200, 60, 60);
        box(page, "搜索商品", EditorInfo.IME_ACTION_SEARCH, true);
        box(page, "发消息", EditorInfo.IME_ACTION_SEND, true);
        box(page, "备注", EditorInfo.IME_ACTION_DONE, false);
        TextView label = new TextView(this);
        label.setText("给店员留言");
        page.addView(label);
        EditText nameless = new EditText(this);
        nameless.setText("周三开门吗"); nameless.setSingleLine(true);
        page.addView(nameless, new LinearLayout.LayoutParams(-1, 160));
        page.addView(log = new TextView(this));
        log.setText("nothing yet");
        setContentView(page);
    }
}
