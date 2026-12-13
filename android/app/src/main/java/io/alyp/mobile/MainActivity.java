package io.alyp.mobile;

import android.app.Activity;
import android.os.Bundle;
import android.widget.TextView;

public class MainActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        ((TextView) findViewById(R.id.statusBadge)).setText("Ready");
        ((TextView) findViewById(R.id.statusTitle)).setText("Alyp Mobile");
        ((TextView) findViewById(R.id.statusDetail)).setText(
                "Dashboard is ready. Connect Alyp from Android Studio or USB.");
    }
}
