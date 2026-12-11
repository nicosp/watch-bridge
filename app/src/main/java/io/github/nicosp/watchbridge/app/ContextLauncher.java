// SPDX-License-Identifier: GPL-3.0-or-later
package io.github.nicosp.watchbridge.app;

import android.app.PendingIntent;
import android.companion.CompanionDeviceManager;
import android.content.ActivityNotFoundException;
import android.content.ContentUris;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.provider.CalendarContract;
import android.provider.CallLog;
import android.provider.ContactsContract;
import android.util.Log;

import io.github.nicosp.watchbridge.R;
import io.github.nicosp.watchbridge.services.ContextCodec;

/**
 * "Open on phone" (/system/context, services/context/CONTEXT.md): opens what the watch asked for
 * with standard Android intents, so it works with whichever calendar, contacts, messages or
 * browser app the user has. Android lets a companion app (our watch association) start a screen
 * from the background; without the association the user gets a notification to tap instead.
 */
final class ContextLauncher {
    private static final String TAG = "OpenOnPhone";
    private ContextLauncher() {}

    /** Returns ContextCodec.SUCCESS, or the reason code the watch gets. */
    static String open(Context ctx, ContextCodec.Target t) {
        Intent i = intent(ctx, t);
        if (i == null || i.resolveActivity(ctx.getPackageManager()) == null) {
            Log.i(TAG, "nothing on this phone opens " + t.kind);
            return ContextCodec.ERROR_NO_MATCHING;
        }
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        if (!associated(ctx)) {
            PendingIntent tap = PendingIntent.getActivity(ctx, t.kind.ordinal(), i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
            Notify.post(ctx, ctx.getString(R.string.context_open_title), ctx.getString(R.string.context_open_text), tap);
            Log.i(TAG, "no watch association: offered " + t.kind + " as a notification");
            return ContextCodec.SUCCESS;
        }
        try {
            ctx.startActivity(i);
            Log.i(TAG, "opened " + t.kind);
            return ContextCodec.SUCCESS;
        } catch (ActivityNotFoundException | SecurityException e) {
            Log.w(TAG, "open " + t.kind + ": " + e);
            return ContextCodec.ERROR_UNKNOWN;
        }
    }

    private static Intent intent(Context ctx, ContextCodec.Target t) {
        switch (t.kind) {
            case CALL_LOG:       return new Intent(Intent.ACTION_VIEW).setType(CallLog.Calls.CONTENT_TYPE);
            case CONTACTS:       return Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_CONTACTS);
            case CONTACT:        return new Intent(Intent.ACTION_VIEW, ContentUris.withAppendedId(ContactsContract.Contacts.CONTENT_URI, t.id));
            case CALENDAR:       return Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_CALENDAR);
            case CALENDAR_EVENT: return new Intent(Intent.ACTION_VIEW, ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, t.id));
            case MESSAGES:       return Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_MESSAGING);
            case EMAIL:          return Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_EMAIL);
            case WEB:            return new Intent(Intent.ACTION_VIEW, Uri.parse(t.text)).addCategory(Intent.CATEGORY_BROWSABLE);
            case MAIL_TO:        return new Intent(Intent.ACTION_SENDTO, Uri.fromParts("mailto", t.text, null));
            case APP: {
                PackageManager pm = ctx.getPackageManager();
                return t.text.equals(ctx.getPackageName()) ? null : pm.getLaunchIntentForPackage(t.text);
            }
            default:             return null;
        }
    }

    private static boolean associated(Context ctx) {
        try {
            CompanionDeviceManager cdm = ctx.getSystemService(CompanionDeviceManager.class);
            return cdm != null && !cdm.getMyAssociations().isEmpty();
        } catch (RuntimeException e) {
            return false;
        }
    }
}
