package com.example.fastaccept.fixture;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/** Local offers only. The receiving app measures from insertion through its own click listener. */
public final class OfferActivity extends Activity {
    private final Handler timer = new Handler(Looper.getMainLooper());
    private LinearLayout list;
    private int round, hits, wrong;
    private long shown;
    private boolean handled;
    private final StringBuilder report = new StringBuilder();
    private static final int ROUNDS = 24;
    private static final String TAG = "FastAcceptFixture";

    private LinearLayout column(LinearLayout parent) {
        LinearLayout box = new LinearLayout(this);
        box.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        box.setOrientation(LinearLayout.VERTICAL);
        if (parent != null) parent.addView(box, -1, -2);
        return box;
    }

    private void line(LinearLayout box, String text) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(15);
        box.addView(view);
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        list = column(null);
        list.setPadding(24, 50, 24, 24);
        setContentView(list);
        line(list, "FastAccept • Local simulation");
        timer.postDelayed(this::next, 1200);
    }

    private void next() {
        list.removeAllViews();
        if (++round > ROUNDS) {
            String result = "DONE rounds=" + ROUNDS + " hits=" + hits + " wrong=" + wrong;
            line(list, result);
            Log.i(TAG, result);
            report.append(result).append('\n');
            try (FileOutputStream output = openFileOutput("rounds.txt", MODE_PRIVATE)) {
                output.write(report.toString().getBytes(StandardCharsets.UTF_8));
            } catch (IOException error) { Log.e(TAG, "Saving benchmark", error); }
            return;
        }
        boolean pair = round % 2 == 0;
        boolean highFirst = round % 4 == 0;
        handled = false;
        line(list, "Local simulation  " + round + " / " + ROUNDS);
        if (getIntent().getBooleanExtra("large", false)) {
            for (int i = 0; i < 21; i++) {
                View spacer = new View(this);
                spacer.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
                list.addView(spacer, 1, 1);
            }
        }
        if (pair && !highFirst) offer(false);
        offer(true);
        if (pair && highFirst) offer(false);
        if (getIntent().getBooleanExtra("large", false)) {
            for (int i = 0; i < 32; i++) {
                View spacer = new View(this);
                spacer.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
                list.addView(spacer, 1, 1);
            }
        }
        shown = SystemClock.elapsedRealtimeNanos();
        Log.i(TAG, "SHOW round=" + round + " cards=" + (pair ? 2 : 1));
        timer.postDelayed(() -> {
            if (!handled) report.append("MISS round=").append(round).append('\n');
            list.removeAllViews();
            timer.postDelayed(this::next, 240);
        }, 820);
    }

    private void offer(boolean winner) {
        int bonus = winner ? 50 + round : 43;
        LinearLayout card = column(column(list));
        card.setPadding(20, 18, 20, 18);
        line(column(card), "₹58 + ₹" + bonus);
        LinearLayout route = column(card);
        line(column(route), "0.1 km");
        line(column(route), "Pickup, " + round);
        line(column(route), "3.7 km");
        line(column(route), "Destination, " + round);
        line(column(card), "Customer added ₹" + bonus + ".0 extra");
        Button accept = new Button(this);
        final int offerRound = round;
        accept.setText("Accept");
        accept.setOnClickListener(v -> {
            long us = (SystemClock.elapsedRealtimeNanos() - shown) / 1000;
            boolean correct = winner && !handled && offerRound == round;
            if (correct) hits++; else wrong++;
            handled = true;
            String receipt = "RECEIVED round=" + offerRound + " ok=" + correct + " insert_to_listener_us=" + us;
            Log.i(TAG, receipt);
            report.append(receipt).append('\n');
            list.removeAllViews();
        });
        column(card).addView(accept, -1, -2);
    }

    @Override protected void onPause() {
        timer.removeCallbacksAndMessages(null);
        super.onPause();
    }
}
