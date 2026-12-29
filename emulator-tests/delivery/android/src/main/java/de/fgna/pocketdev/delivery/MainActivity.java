package de.fgna.pocketdev.delivery;

import android.app.Activity;
import android.os.Bundle;
import android.widget.TextView;

public final class MainActivity extends Activity {
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        TextView message = new TextView(this);
        message.setText(DeliveryStatus.message());
        message.setTextSize(24);
        message.setGravity(android.view.Gravity.CENTER);
        setContentView(message);
    }
}
