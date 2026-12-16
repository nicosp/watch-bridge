/*
 * Assistant test: asks Watch Bridge on the phone to start the phone's voice assistant through
 * the watch, with a vendor AT command sent through the watch's hands-free agent (see README.md).
 * Android hands AT+XEVENT to apps, and Watch Bridge then waits for the AT+BVRA=1 that follows: it
 * makes Android open the listening assistant and make the watch its active call-audio device, and
 * Watch Bridge then opens the call-audio link to the watch.
 *
 * Copyright Watch Bridge contributors. Same licence as the rest of the repository.
 */
#include <app.h>
#include <dlog.h>
#include <Elementary.h>
#include <efl_extension.h>
#include <gio/gio.h>

#define LOG_TAG "ASSISTANT_TEST"

#define HF_NAME "org.bluez.hf_agent"
#define HF_PATH "/org/bluez/handsfree_agent"
#define HF_IFACE "org.tizen.HfApp"

typedef struct {
    Evas_Object *win;
    Evas_Object *label;
} appdata_s;

static void show(appdata_s *ad, const char *text)
{
    char buf[512];
    snprintf(buf, sizeof(buf), "<align=center><font_size=24>%s</font_size></align>", text);
    elm_object_text_set(ad->label, buf);
    dlog_print(DLOG_INFO, LOG_TAG, "%s", text);
}

/* Sends one AT command through the agent's SendAtCmd and shows the result. */
static void send_at(appdata_s *ad, const char *cmd)
{
    GError *err = NULL;
    GDBusConnection *bus = g_bus_get_sync(G_BUS_TYPE_SYSTEM, NULL, &err);
    if (!bus) {
        char buf[300];
        snprintf(buf, sizeof(buf), "No system bus: %s", err ? err->message : "?");
        show(ad, buf);
        g_clear_error(&err);
        return;
    }
    GVariant *ret = g_dbus_connection_call_sync(bus, HF_NAME, HF_PATH, HF_IFACE, "SendAtCmd",
            g_variant_new("(s)", cmd), NULL, G_DBUS_CALL_FLAGS_NONE, 5000, NULL, &err);
    char buf[400];
    if (ret) {
        snprintf(buf, sizeof(buf), "Sent. Speak when the phone's assistant is listening.");
        g_variant_unref(ret);
    } else {
        /* AccessDenied: the policy refused the app. Other errors: e.g. no hands-free link
         * (turn on Bluetooth call audio for the watch on the phone). */
        snprintf(buf, sizeof(buf), "%s failed:<br>%s", cmd, err ? err->message : "?");
        g_clear_error(&err);
    }
    show(ad, buf);
    g_object_unref(bus);
}

static void start_clicked(void *data, Evas_Object *obj, void *event_info)
{
    /* Watch Bridge first, then the voice request: Android opens the listening assistant and makes
     * the watch its active call-audio device, which it never does for a watch by itself, and Watch
     * Bridge, waiting for that, opens the call audio at once. The other way round the XEVENT waits
     * about 5 s for Android's answer to AT+BVRA, and the assistant listens on the phone meanwhile. */
    send_at(data, "AT+XEVENT=WATCHBRIDGE,ASSIST");
    send_at(data, "AT+BVRA=1");
}

static void stop_clicked(void *data, Evas_Object *obj, void *event_info)
{
    send_at(data, "AT+XEVENT=WATCHBRIDGE,STOP");
}

static void win_back_cb(void *data, Evas_Object *obj, void *event_info)
{
    ui_app_exit();
}

static Evas_Object *add_button(Evas_Object *box, const char *text, Evas_Smart_Cb cb, void *data)
{
    Evas_Object *btn = elm_button_add(box);
    elm_object_text_set(btn, text);
    evas_object_size_hint_weight_set(btn, EVAS_HINT_EXPAND, 0);
    evas_object_size_hint_align_set(btn, EVAS_HINT_FILL, 0.5);
    evas_object_smart_callback_add(btn, "clicked", cb, data);
    elm_box_pack_end(box, btn);
    evas_object_show(btn);
    return btn;
}

static bool app_create(void *data)
{
    appdata_s *ad = data;

    ad->win = elm_win_util_standard_add("assistanttest", "Assistant test");
    elm_win_autodel_set(ad->win, EINA_TRUE);
    eext_object_event_callback_add(ad->win, EEXT_CALLBACK_BACK, win_back_cb, ad);

    Evas_Object *conform = elm_conformant_add(ad->win);
    evas_object_size_hint_weight_set(conform, EVAS_HINT_EXPAND, EVAS_HINT_EXPAND);
    elm_win_resize_object_add(ad->win, conform);
    evas_object_show(conform);

    /* Padding keeps the buttons inside the round screen. */
    Evas_Object *box = elm_box_add(conform);
    elm_box_padding_set(box, 0, 16);
    evas_object_size_hint_weight_set(box, EVAS_HINT_EXPAND, EVAS_HINT_EXPAND);
    evas_object_size_hint_padding_set(box, 60, 60, 70, 70);
    elm_object_content_set(conform, box);
    evas_object_show(box);

    add_button(box, "Start assistant", start_clicked, ad);
    add_button(box, "Stop", stop_clicked, ad);

    ad->label = elm_label_add(box);
    elm_label_line_wrap_set(ad->label, ELM_WRAP_MIXED);
    evas_object_size_hint_weight_set(ad->label, EVAS_HINT_EXPAND, 0);
    evas_object_size_hint_align_set(ad->label, EVAS_HINT_FILL, 0.5);
    elm_box_pack_end(box, ad->label);
    evas_object_show(ad->label);
    show(ad, "Needs call audio on, and the test on in Watch Bridge");

    evas_object_show(ad->win);
    return true;
}

/* Every launch, the first and each one while running, starts the assistant: so the watch's
 * "double press Home key" setting, set to this app, starts it with one gesture. */
static void app_control(app_control_h app_control, void *data)
{
    start_clicked(data, NULL, NULL);
}

int main(int argc, char *argv[])
{
    appdata_s ad = {0};
    ui_app_lifecycle_callback_s cb = {0};
    cb.create = app_create;
    cb.app_control = app_control;
    return ui_app_main(argc, argv, &cb, &ad);
}
