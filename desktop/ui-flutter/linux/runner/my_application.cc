#include "my_application.h"

#include <flutter_linux/flutter_linux.h>
#include <gtk/gtk.h>

#include "flutter/generated_plugin_registrant.h"

struct _MyApplication {
  GtkApplication parent_instance;
  char** dart_entrypoint_arguments;
  GtkWindow* main_window;
  FlMethodChannel* window_channel;
  guint32 last_press_time;
  gint last_press_root_x;
  gint last_press_root_y;
  gboolean confirm_close;
  gboolean force_closing;
};

G_DEFINE_TYPE(MyApplication, my_application, GTK_TYPE_APPLICATION)

struct FileDialogCtx {
  FlMethodCall* call;
};

static void on_file_dialog_response(GtkNativeDialog* native,
                                    gint response_id,
                                    gpointer user_data) {
  auto* ctx = static_cast<FileDialogCtx*>(user_data);
  g_autoptr(FlValue) out_val = nullptr;
  if (response_id == GTK_RESPONSE_ACCEPT) {
    gchar* filename =
        gtk_file_chooser_get_filename(GTK_FILE_CHOOSER(native));
    if (filename) {
      out_val = fl_value_new_string(filename);
      g_free(filename);
    }
  }
  g_autoptr(FlMethodResponse) resp =
      FL_METHOD_RESPONSE(fl_method_success_response_new(out_val));
  fl_method_call_respond(ctx->call, resp, nullptr);
  g_object_unref(ctx->call);
  delete ctx;
  g_object_unref(native);
}

static gboolean on_view_button_press(GtkWidget* widget,
                                     GdkEventButton* event,
                                     gpointer user_data) {
  MyApplication* self = MY_APPLICATION(user_data);
  self->last_press_time = event->time;
  self->last_press_root_x = static_cast<gint>(event->x_root);
  self->last_press_root_y = static_cast<gint>(event->y_root);

  // Forward mouse Back / Forward side buttons (GTK buttons 8 and 9) to Dart.
  if (self->window_channel) {
    if (event->button == 8) {
      fl_method_channel_invoke_method(self->window_channel, "navBack", nullptr,
                                      nullptr, nullptr, nullptr);
      return TRUE;
    }
    if (event->button == 9) {
      fl_method_channel_invoke_method(self->window_channel, "navForward",
                                      nullptr, nullptr, nullptr, nullptr);
      return TRUE;
    }
  }

  // Support borderless edge resize in floating Wayland/X11 sessions when undecorated.
  if (event->button == 1 && self->main_window &&
      !gtk_window_is_maximized(self->main_window)) {
    GtkAllocation alloc{};
    gtk_widget_get_allocation(widget, &alloc);
    const double b = 8.0;
    const bool on_l = event->x < b;
    const bool on_r = event->x > alloc.width - b;
    const bool on_t = event->y < b && event->x < alloc.width - 136.0;
    const bool on_b = event->y > alloc.height - b;
    GdkWindowEdge edge = GDK_WINDOW_EDGE_SOUTH_EAST;
    bool hit = true;
    if (on_t && on_l) edge = GDK_WINDOW_EDGE_NORTH_WEST;
    else if (on_t && on_r) edge = GDK_WINDOW_EDGE_NORTH_EAST;
    else if (on_b && on_l) edge = GDK_WINDOW_EDGE_SOUTH_WEST;
    else if (on_b && on_r) edge = GDK_WINDOW_EDGE_SOUTH_EAST;
    else if (on_l) edge = GDK_WINDOW_EDGE_WEST;
    else if (on_r) edge = GDK_WINDOW_EDGE_EAST;
    else if (on_t) edge = GDK_WINDOW_EDGE_NORTH;
    else if (on_b) edge = GDK_WINDOW_EDGE_SOUTH;
    else hit = false;
    if (hit) {
      gtk_window_begin_resize_drag(self->main_window, edge, 1,
                                   self->last_press_root_x,
                                   self->last_press_root_y, event->time);
      return TRUE;
    }
  }
  return FALSE;
}

static gboolean on_main_window_delete_event(GtkWidget* /*widget*/,
                                            GdkEvent* /*event*/,
                                            gpointer user_data) {
  MyApplication* self = MY_APPLICATION(user_data);
  if (self->confirm_close && !self->force_closing && self->window_channel) {
    fl_method_channel_invoke_method(self->window_channel, "closeRequested",
                                    nullptr, nullptr, nullptr, nullptr);
    return TRUE;
  }
  return FALSE;
}

static void on_main_window_destroy(GtkWidget* /*widget*/, gpointer user_data) {
  MyApplication* self = MY_APPLICATION(user_data);
  self->main_window = nullptr;
}

static void window_method_call_cb(FlMethodChannel* /*channel*/,
                                  FlMethodCall* call,
                                  gpointer user_data) {
  MyApplication* self = MY_APPLICATION(user_data);
  GtkWindow* win = self->main_window;
  const gchar* method = fl_method_call_get_name(call);
  g_autoptr(FlMethodResponse) response = nullptr;

  if (g_strcmp0(method, "startDrag") == 0) {
    if (win) {
      // Pass real GDK button-press timestamp/serial so Wayland/Hyprland xdg_toplevel_move succeeds!
      guint32 ts = self->last_press_time ? self->last_press_time : GDK_CURRENT_TIME;
      gtk_window_begin_move_drag(win, 1, self->last_press_root_x,
                                 self->last_press_root_y, ts);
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
    self->force_closing = TRUE;
    if (win) gtk_window_close(win);
    response = FL_METHOD_RESPONSE(fl_method_success_response_new(nullptr));
  } else if (g_strcmp0(method, "setConfirmClose") == 0) {
    FlValue* args = fl_method_call_get_args(call);
    if (args && fl_value_get_type(args) == FL_VALUE_TYPE_BOOL) {
      self->confirm_close = fl_value_get_bool(args) ? TRUE : FALSE;
    }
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
    const gchar* title = is_folder ? "Select Folder" : "Select File";
    FlValue* args = fl_method_call_get_args(call);
    if (args && fl_value_get_type(args) == FL_VALUE_TYPE_MAP) {
      FlValue* t = fl_value_lookup_string(args, "title");
      if (t && fl_value_get_type(t) == FL_VALUE_TYPE_STRING) {
        title = fl_value_get_string(t);
      }
    }
    GtkFileChooserNative* native = gtk_file_chooser_native_new(
        title, win,
        is_folder ? GTK_FILE_CHOOSER_ACTION_SELECT_FOLDER
                  : GTK_FILE_CHOOSER_ACTION_OPEN,
        "_Open", "_Cancel");
    if (!is_folder && args && fl_value_get_type(args) == FL_VALUE_TYPE_MAP) {
      FlValue* exts = fl_value_lookup_string(args, "extensions");
      if (exts && fl_value_get_type(exts) == FL_VALUE_TYPE_LIST &&
          fl_value_get_length(exts) > 0) {
        GtkFileFilter* filter = gtk_file_filter_new();
        gtk_file_filter_set_name(filter, "Supported Files");
        for (size_t i = 0; i < fl_value_get_length(exts); i++) {
          FlValue* e = fl_value_get_list_value(exts, i);
          if (e && fl_value_get_type(e) == FL_VALUE_TYPE_STRING) {
            g_autofree gchar* pat = g_strdup_printf("*.%s", fl_value_get_string(e));
            gtk_file_filter_add_pattern(filter, pat);
          }
        }
        gtk_file_chooser_add_filter(GTK_FILE_CHOOSER(native), filter);
      }
    }
    // Non-blocking async portal dialog (never blocks GLib/Flutter main loop on Wayland/Hyprland!)
    auto* ctx = new FileDialogCtx{FL_METHOD_CALL(g_object_ref(call))};
    g_signal_connect(native, "response", G_CALLBACK(on_file_dialog_response), ctx);
    gtk_native_dialog_show(GTK_NATIVE_DIALOG(native));
    return;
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
  g_signal_connect(window, "delete-event",
                   G_CALLBACK(on_main_window_delete_event), self);
  g_signal_connect(window, "destroy", G_CALLBACK(on_main_window_destroy), self);
  gtk_window_set_default_size(window, 1360, 840);
  gtk_window_set_decorated(window, FALSE);
  gtk_window_set_title(window, "Soniva");

  // Enforce safe minimum bounds so Hyprland tiling never crushes the layout.
  GdkGeometry geom{};
  geom.min_width = 460;
  geom.min_height = 560;
  gtk_window_set_geometry_hints(window, nullptr, &geom, GDK_HINT_MIN_SIZE);

  g_autoptr(FlDartProject) project = fl_dart_project_new();
  fl_dart_project_set_dart_entrypoint_arguments(
      project, self->dart_entrypoint_arguments);

  FlView* view = fl_view_new(project);
  GdkRGBA background_color;
  gdk_rgba_parse(&background_color, "#0D0B12");
  fl_view_set_background_color(view, &background_color);
  gtk_widget_show(GTK_WIDGET(view));
  gtk_container_add(GTK_CONTAINER(window), GTK_WIDGET(view));
  g_signal_connect(view, "button-press-event", G_CALLBACK(on_view_button_press),
                   self);

  // Map toplevel immediately — deferring show until first-frame can deadlock on Wayland/Hyprland+NVIDIA!
  gtk_widget_show(GTK_WIDGET(window));

  fl_register_plugins(FL_PLUGIN_REGISTRY(view));

  FlEngine* engine = fl_view_get_engine(view);
  g_autoptr(FlStandardMethodCodec) codec = fl_standard_method_codec_new();
  g_clear_object(&self->window_channel);
  self->window_channel = fl_method_channel_new(
      fl_engine_get_binary_messenger(engine), "soniva/window",
      FL_METHOD_CODEC(codec));
  fl_method_channel_set_method_call_handler(
      self->window_channel, window_method_call_cb, g_object_ref(self),
      g_object_unref);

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
  g_clear_object(&self->window_channel);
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
