#include "my_application.h"

#include <flutter_linux/flutter_linux.h>
#include <gtk/gtk.h>

#include "flutter/generated_plugin_registrant.h"

struct _MyApplication {
  GtkApplication parent_instance;
  char** dart_entrypoint_arguments;
  GtkWindow* main_window;
};

G_DEFINE_TYPE(MyApplication, my_application, GTK_TYPE_APPLICATION)

static void first_frame_cb(MyApplication* self, FlView* view) {
  gtk_widget_show(gtk_widget_get_toplevel(GTK_WIDGET(view)));
}

static void window_method_call_cb(FlMethodChannel* channel,
                                  FlMethodCall* call,
                                  gpointer user_data) {
  MyApplication* self = MY_APPLICATION(user_data);
  GtkWindow* win = self->main_window;
  const gchar* method = fl_method_call_get_name(call);
  g_autoptr(FlMethodResponse) response = nullptr;

  if (g_strcmp0(method, "startDrag") == 0) {
    if (win) {
      GdkDisplay* display = gtk_widget_get_display(GTK_WIDGET(win));
      GdkSeat* seat = gdk_display_get_default_seat(display);
      GdkDevice* ptr = seat ? gdk_seat_get_pointer(seat) : nullptr;
      gint rx = 0, ry = 0;
      if (ptr) gdk_device_get_position(ptr, nullptr, &rx, &ry);
      gtk_window_begin_move_drag(win, 1, rx, ry, GDK_CURRENT_TIME);
    }
    response = FL_METHOD_RESPONSE(fl_method_success_response_new(nullptr));
  } else if (g_strcmp0(method, "minimize") == 0) {
    if (win) gtk_window_iconify(win);
    response = FL_METHOD_RESPONSE(fl_method_success_response_new(nullptr));
  } else if (g_strcmp0(method, "toggleMaximize") == 0) {
    if (win) {
      if (gtk_window_is_maximized(win)) {
        gtk_window_unmaximize(win);
      } else {
        gtk_window_maximize(win);
      }
    }
    response = FL_METHOD_RESPONSE(fl_method_success_response_new(nullptr));
  } else if (g_strcmp0(method, "close") == 0) {
    if (win) gtk_window_close(win);
    response = FL_METHOD_RESPONSE(fl_method_success_response_new(nullptr));
  } else if (g_strcmp0(method, "setTitle") == 0) {
    FlValue* args = fl_method_call_get_args(call);
    if (win && args && fl_value_get_type(args) == FL_VALUE_TYPE_STRING) {
      gtk_window_set_title(win, fl_value_get_string(args));
    }
    response = FL_METHOD_RESPONSE(fl_method_success_response_new(nullptr));
  } else if (g_strcmp0(method, "setWmManaged") == 0 ||
             g_strcmp0(method, "setDark") == 0) {
    response = FL_METHOD_RESPONSE(fl_method_success_response_new(nullptr));
  } else if (g_strcmp0(method, "pickFolder") == 0 ||
             g_strcmp0(method, "pickFile") == 0) {
    gboolean is_folder = g_strcmp0(method, "pickFolder") == 0;
    GtkFileChooserNative* native = gtk_file_chooser_native_new(
        is_folder ? "Select Folder" : "Select File", win,
        is_folder ? GTK_FILE_CHOOSER_ACTION_SELECT_FOLDER
                  : GTK_FILE_CHOOSER_ACTION_OPEN,
        "_Open", "_Cancel");
    g_autoptr(FlValue) out_val = nullptr;
    if (gtk_native_dialog_run(GTK_NATIVE_DIALOG(native)) ==
        GTK_RESPONSE_ACCEPT) {
      gchar* filename =
          gtk_file_chooser_get_filename(GTK_FILE_CHOOSER(native));
      if (filename) {
        out_val = fl_value_new_string(filename);
        g_free(filename);
      }
    }
    g_object_unref(native);
    response = FL_METHOD_RESPONSE(fl_method_success_response_new(out_val));
  } else {
    response = FL_METHOD_RESPONSE(fl_method_not_implemented_response_new());
  }

  fl_method_call_respond(call, response, nullptr);
}

static void my_application_activate(GApplication* application) {
  MyApplication* self = MY_APPLICATION(application);

  GtkWindow* window =
      GTK_WINDOW(gtk_application_window_new(GTK_APPLICATION(application)));
  self->main_window = window;
  gtk_window_set_default_size(window, 1360, 840);
  gtk_window_set_decorated(window, FALSE);
  gtk_window_set_title(window, "Soniva");

  g_autoptr(FlDartProject) project = fl_dart_project_new();
  fl_dart_project_set_dart_entrypoint_arguments(
      project, self->dart_entrypoint_arguments);

  FlView* view = fl_view_new(project);
  GdkRGBA background_color;
  gdk_rgba_parse(&background_color, "#0D0B12");
  fl_view_set_background_color(view, &background_color);
  gtk_widget_show(GTK_WIDGET(view));
  gtk_container_add(GTK_CONTAINER(window), GTK_WIDGET(view));

  g_signal_connect_swapped(view, "first-frame", G_CALLBACK(first_frame_cb),
                           self);
  gtk_widget_realize(GTK_WIDGET(view));

  fl_register_plugins(FL_PLUGIN_REGISTRY(view));

  FlEngine* engine = fl_view_get_engine(view);
  g_autoptr(FlStandardMethodCodec) codec = fl_standard_method_codec_new();
  g_autoptr(FlMethodChannel) ch = fl_method_channel_new(
      fl_engine_get_binary_messenger(engine), "soniva/window",
      FL_METHOD_CODEC(codec));
  fl_method_channel_set_method_call_handler(ch, window_method_call_cb,
                                            g_object_ref(self), g_object_unref);

  gtk_widget_grab_focus(GTK_WIDGET(view));
}

static gboolean my_application_local_command_line(GApplication* application,
                                                  gchar*** arguments,
                                                  int* exit_status) {
  MyApplication* self = MY_APPLICATION(application);
  self->dart_entrypoint_arguments = g_strdupv(*arguments + 1);

  g_autoptr(GError) error = nullptr;
  if (!g_application_register(application, nullptr, &error)) {
    g_warning("Failed to register: %s", error->message);
    *exit_status = 1;
    return TRUE;
  }

  g_application_activate(application);
  *exit_status = 0;
  return TRUE;
}

static void my_application_startup(GApplication* application) {
  G_APPLICATION_CLASS(my_application_parent_class)->startup(application);
}

static void my_application_shutdown(GApplication* application) {
  G_APPLICATION_CLASS(my_application_parent_class)->shutdown(application);
}

static void my_application_dispose(GObject* object) {
  MyApplication* self = MY_APPLICATION(object);
  g_clear_pointer(&self->dart_entrypoint_arguments, g_strfreev);
  G_OBJECT_CLASS(my_application_parent_class)->dispose(object);
}

static void my_application_class_init(MyApplicationClass* klass) {
  G_APPLICATION_CLASS(klass)->activate = my_application_activate;
  G_APPLICATION_CLASS(klass)->local_command_line =
      my_application_local_command_line;
  G_APPLICATION_CLASS(klass)->startup = my_application_startup;
  G_APPLICATION_CLASS(klass)->shutdown = my_application_shutdown;
  G_OBJECT_CLASS(klass)->dispose = my_application_dispose;
}

static void my_application_init(MyApplication* self) {}

MyApplication* my_application_new() {
  g_set_prgname(APPLICATION_ID);
  return MY_APPLICATION(g_object_new(my_application_get_type(),
                                     "application-id", APPLICATION_ID, "flags",
                                     G_APPLICATION_NON_UNIQUE, nullptr));
}
