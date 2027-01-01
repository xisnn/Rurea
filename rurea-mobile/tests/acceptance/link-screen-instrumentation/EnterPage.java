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
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL); page.setPadding(60, 200, 60, 60);
        box(page, "搜索商品", EditorInfo.IME_ACTION_SEARCH, true);
        box(page, "发消息", EditorInfo.IME_ACTION_SEND, true);
        box(page, "备注", EditorInfo.IME_ACTION_DONE, false);
        page.addView(log = new TextView(this));
        log.setText("nothing yet");
        setContentView(page);
    }
}
