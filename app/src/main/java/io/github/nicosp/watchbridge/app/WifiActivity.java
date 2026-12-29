// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.nicosp.watchbridge.app;

import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.ImageDecoder;
import android.net.Uri;
import android.os.Bundle;
import android.provider.MediaStore;
import android.text.InputType;
import android.text.method.PasswordTransformationMethod;
import android.view.View;
import android.util.Log;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import io.github.nicosp.watchbridge.R;
import io.github.nicosp.watchbridge.services.HostManagerSession;
import io.github.nicosp.watchbridge.services.WifiNetwork;
import io.github.nicosp.watchbridge.services.WifiNetwork.Security;

import java.util.List;

/**
 * Sends a Wi-Fi network to the watch, so its password needn't be typed there: filled in by hand, from a
 * Wi-Fi QR code (QrScanActivity) or from a picture of one, chosen here or shared to this screen, as a
 * phone can't scan its own screen. Other apps can open it, but only the user's tap sends anything.
 * Android doesn't let apps read the phone's saved passwords. Nothing here is stored or logged.
 */
public final class WifiActivity extends Screen {
    private static final int REQ_SCAN = 1, REQ_PICTURE = 2;
    private static final Security[] KINDS = { Security.WPA, Security.WPA3, Security.OPEN };

    private EditText name, password;
    private LinearLayout kind, passwordBox;
    private Ui.Setting hidden;
    private TextView status;
    private Security security = Security.WPA;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        LinearLayout root = page(16);
        Ui.note(this, root, getString(R.string.wifi_intro));
        LinearLayout qr = Ui.section(this, root, null);
        Ui.navRow(this, qr, R.drawable.ic_qr_code_scanner, getString(R.string.wifi_scan), getString(R.string.wifi_scan_detail),
            v -> startActivityForResult(new Intent(this, QrScanActivity.class), REQ_SCAN));
        Ui.navRow(this, qr, R.drawable.ic_photo_library, getString(R.string.wifi_picture), getString(R.string.wifi_picture_detail),
            v -> startActivityForResult(new Intent(MediaStore.ACTION_PICK_IMAGES).setType("image/*"), REQ_PICTURE));   // Photo Picker: no permission needed

        Ui.header(this, root, getString(R.string.wifi_network));
        name = field(root, R.string.wifi_name, InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        LinearLayout box = Ui.section(this, root, null);
        kind = Ui.navRow(this, box, 0, getString(R.string.wifi_security), kindLabel(security), v -> pickKind());
        hidden = Ui.setting(this, box, getString(R.string.wifi_hidden), getString(R.string.wifi_hidden_detail), false, false, on -> {});
        passwordBox = Ui.column(this); root.addView(passwordBox);
        password = field(passwordBox, R.string.wifi_password, InputType.TYPE_TEXT_VARIATION_PASSWORD);
        Ui.switchRow(this, passwordBox, getString(R.string.wifi_show_password), false, on -> {
            int at = password.getSelectionEnd();
            password.setTransformationMethod(on ? null : PasswordTransformationMethod.getInstance());
            password.setSelection(Math.max(0, at));
        });
        Ui.primaryButton(this, root, getString(R.string.wifi_send), v -> send());
        status = statusNote(root);
        Ui.note(this, root, getString(R.string.wifi_limits));
        Uri shared = b == null && Intent.ACTION_SEND.equals(getIntent().getAction()) ? getIntent().getParcelableExtra(Intent.EXTRA_STREAM, Uri.class) : null;
        if (shared != null) picture(shared);
    }
    private EditText field(LinearLayout into, int hint, int type) {
        EditText e = new EditText(this); e.setHint(hint); e.setSingleLine();
        e.setInputType(InputType.TYPE_CLASS_TEXT | type);
        e.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);         // not this app's login
        into.addView(e, new LinearLayout.LayoutParams(-1, -2));
        return e;
    }

    private String kindLabel(Security s) {
        return getString(s == Security.WPA ? R.string.wifi_wpa : s == Security.WPA3 ? R.string.wifi_wpa3 : R.string.wifi_open);
    }
    private void pickKind() {
        String[] l = new String[KINDS.length]; int at = 0;
        for (int i = 0; i < l.length; i++) { l[i] = kindLabel(KINDS[i]); if (KINDS[i] == security) at = i; }
        new AlertDialog.Builder(this).setTitle(R.string.wifi_security)
            .setSingleChoiceItems(l, at, (d, w) -> { setKind(KINDS[w]); d.dismiss(); }).setNegativeButton(android.R.string.cancel, null).show();
    }
    private void setKind(Security s) {
        security = s; Ui.setDetail(kind, kindLabel(s));
        passwordBox.setVisibility(s == Security.OPEN ? View.GONE : View.VISIBLE);
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (res != RESULT_OK || data == null) return;
        if (req == REQ_SCAN) fill(data.getStringExtra(QrScanActivity.EXTRA_TEXT));
        else if (req == REQ_PICTURE && data.getData() != null) picture(data.getData());
    }
    private void picture(Uri u) {
        new Thread(() -> { String t = readPicture(u); runOnUiThread(() -> { if (!isDestroyed()) fill(t); }); }, "qr-picture").start();
    }
    private String readPicture(Uri u) {
        try {
            Bitmap b = ImageDecoder.decodeBitmap(ImageDecoder.createSource(getContentResolver(), u), (d, info, s) -> {
                d.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE);
                int l = Math.max(info.getSize().getWidth(), info.getSize().getHeight());
                if (l > 3000) d.setTargetSampleSize((l + 2999) / 3000);    // screenshots stay whole, large photos don't fill the memory
            });
            int w = b.getWidth(), h = b.getHeight(); int[] px = new int[w * h];
            b.getPixels(px, 0, w, 0, 0, w, h); b.recycle();
            return QrReader.picture(px, w, h);
        } catch (Exception | OutOfMemoryError e) { return null; }
    }
    /** Fills the form in; the user sends it. */
    private void fill(String qr) {
        WifiNetwork n = WifiNetwork.fromQr(qr);
        if (n == null) { status.setText(qr == null ? R.string.wifi_qr_none : R.string.wifi_scan_other); return; }
        name.setText(n.name); password.setText(n.password); setKind(n.security); hidden.sw.setChecked(n.hidden);
        status.setText(R.string.wifi_qr_read);
    }

    private void send() {
        WifiNetwork n = new WifiNetwork(name.getText().toString(), password.getText().toString(), security, hidden.sw.isChecked());
        WifiNetwork.Problem p = n.problem();
        if (p != null) { status.setText(problemText(p)); return; }
        HostManagerSession hm = live();
        List<HostManagerSession.Out> outs = hm == null ? List.of() : hm.sendWifi(n);
        boolean sent = !outs.isEmpty() && WatchService.sendHostManager(outs);
        Log.i("WifiActivity", "to the watch: " + n + (sent ? " sent" : " not sent"));    // n shows no name or password
        if (!sent) { status.setText(R.string.faces_connect_first); return; }
        status.setText(getString(R.string.wifi_sent, n.name) + (n.security == Security.OPEN ? "" : "\n\n" + getString(R.string.wifi_sent_other_kind)));
    }
    private String problemText(WifiNetwork.Problem p) {
        switch (p) {
            case NAME_MISSING: return getString(R.string.wifi_name_missing);
            case NAME_TOO_LONG: return getString(R.string.wifi_name_long);
            case NAME_INVALID: return getString(R.string.wifi_name_invalid);
            case PASSWORD_INVALID: return getString(R.string.wifi_password_invalid);
            default: return getString(security == Security.WPA ? R.string.wifi_password_length : R.string.wifi_password_length_wpa3);
        }
    }
}
