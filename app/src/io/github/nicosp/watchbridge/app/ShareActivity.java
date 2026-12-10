package io.github.nicosp.watchbridge.app;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.util.Log;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

import io.github.nicosp.watchbridge.R;
import io.github.nicosp.watchbridge.services.WatchRouter;

/**
 * "Share with" target: photos or music shared from any app (a gallery, a file manager, a music
 * app) go to the watch through the same path as the Photos and Music buttons (MediaPush).
 * Samsung's plugin has the same entry point for photos (SAGAlleryShareActivity, GALLERY.md §2.1).
 * No UI of its own: it checks, starts the send and closes; progress and the result come as the
 * usual notifications.
 */
public class ShareActivity extends Activity {
    private static final String TAG = "ShareActivity";

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        try { handle(getIntent()); } finally { finish(); }
    }

    private void handle(Intent in) {
        List<Uri> uris = sharedUris(in);
        String type = in.getType() == null ? "" : in.getType();
        boolean music = type.startsWith("audio/");
        if (uris.isEmpty() || !(music || type.startsWith("image/"))) { Log.w(TAG, "nothing to send: " + in.getAction() + " " + type); return; }
        String profile = music ? WatchRouter.P_MUSIC : WatchRouter.P_GALLERY_TX;
        if (!Features.enabled(this, profile)) { toast(music ? R.string.share_music_off : R.string.share_photos_off); return; }
        if (WatchService.connectedAddress() == null) { toast(R.string.share_not_connected); return; }
        // The sharing app's read grant ends with this activity; MediaPush copies the files on a
        // background thread afterwards, so keep read access for our own package until it's done.
        for (Uri u : uris) {
            try { grantUriPermission(getPackageName(), u, Intent.FLAG_GRANT_READ_URI_PERMISSION); }
            catch (SecurityException e) { Log.w(TAG, "no read access to " + u + ": " + e.getMessage()); }
        }
        Log.i(TAG, "sharing " + uris.size() + (music ? " track(s)" : " photo(s)") + " to the watch");
        Toast.makeText(this, getResources().getQuantityString(music ? R.plurals.share_sending_music : R.plurals.share_sending_photos,
                uris.size(), uris.size()), Toast.LENGTH_SHORT).show();
        if (music) MediaPush.sendMusic(this, uris); else MediaPush.sendPhotos(this, uris);
    }

    private static List<Uri> sharedUris(Intent in) {
        List<Uri> uris = new ArrayList<>();
        if (Intent.ACTION_SEND.equals(in.getAction())) {
            Uri u = in.getParcelableExtra(Intent.EXTRA_STREAM, Uri.class);
            if (u != null) uris.add(u);
        } else if (Intent.ACTION_SEND_MULTIPLE.equals(in.getAction())) {
            ArrayList<Uri> l = in.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri.class);
            if (l != null) for (Uri u : l) if (u != null) uris.add(u);
        }
        if (uris.isEmpty() && in.getClipData() != null)                          // some apps only fill ClipData
            for (int i = 0; i < in.getClipData().getItemCount(); i++) { Uri u = in.getClipData().getItemAt(i).getUri(); if (u != null) uris.add(u); }
        return uris;
    }

    private void toast(int res) { Toast.makeText(this, res, Toast.LENGTH_LONG).show(); }
}
