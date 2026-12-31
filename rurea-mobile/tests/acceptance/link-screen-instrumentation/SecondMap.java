package com.dshpocket.agent;

import android.app.Activity;
import android.os.Bundle;
import android.widget.TextView;

/** Java, because this page runs without the Kotlin library of the app under test. */
public class SecondMap extends Activity {
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        TextView text = new TextView(this);
        text.setPadding(60, 200, 60, 60);
        text.setText("second map: " + getIntent().getDataString());
        setContentView(text);
    }
}
