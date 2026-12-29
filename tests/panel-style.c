#include <gtk/gtk.h>
#include <stdint.h>

/* XFCE 4.18 exposes a construct-only integer id on XfcePanelWindow. */
typedef struct { GtkWindow parent; gint id; } XfcePanelWindow;
typedef GtkWindowClass XfcePanelWindowClass;
G_DEFINE_TYPE(XfcePanelWindow, panel_window, GTK_TYPE_WINDOW)

static void panel_window_set_property(GObject *obj, guint property,
                                      const GValue *value, GParamSpec *spec) {
    if (property == 1) ((XfcePanelWindow *)obj)->id = g_value_get_int(value);
    else G_OBJECT_WARN_INVALID_PROPERTY_ID(obj, property, spec);
}

static void panel_window_get_property(GObject *obj, guint property,
                                      GValue *value, GParamSpec *spec) {
    if (property == 1) g_value_set_int(value, ((XfcePanelWindow *)obj)->id);
    else G_OBJECT_WARN_INVALID_PROPERTY_ID(obj, property, spec);
}

static void panel_window_class_init(XfcePanelWindowClass *klass) {
    GObjectClass *obj = G_OBJECT_CLASS(klass);
    obj->set_property = panel_window_set_property;
    obj->get_property = panel_window_get_property;
    g_object_class_install_property(obj, 1, g_param_spec_int(
        "id", NULL, NULL, 0, G_MAXINT, 0, G_PARAM_READWRITE | G_PARAM_CONSTRUCT_ONLY));
}

static void panel_window_init(XfcePanelWindow *window) { (void)window; }

static uint32_t pixel(cairo_surface_t *image, int x, int y) {
    cairo_surface_flush(image);
    return ((uint32_t *)(cairo_image_surface_get_data(image) +
                         y * cairo_image_surface_get_stride(image)))[x];
}

static void check_color(uint32_t actual, uint32_t expected) {
    /* Cairo ARGB32 uses premultiplied channels; allow one unit for rounding. */
    for (int bit = 0; bit < 32; bit += 8) {
        int a = (actual >> bit) & 255;
        int b = (expected >> bit) & 255;
        g_assert_cmpint(ABS(a - b), <=, 1);
    }
}

static void check_panel(gint id, const char *class, uint32_t fill) {
    GtkWidget *panel = g_object_new(panel_window_get_type(), "id", id,
                                   "name", "XfcePanelWindow", NULL);
    GtkWidget *child = gtk_box_new(GTK_ORIENTATION_HORIZONTAL, 0);
    gtk_container_add(GTK_CONTAINER(panel), child);
    GtkStyleContext *context = gtk_widget_get_style_context(panel);
    gtk_style_context_add_class(context, "xfce4-panel");
    gtk_style_context_add_class(context, "horizontal");
    GtkCssProvider *application = gtk_css_provider_new();
    gtk_css_provider_load_from_data(application,
        ".xfce4-panel.background { background-color: transparent; }", -1, NULL);
    gtk_style_context_add_provider(context, GTK_STYLE_PROVIDER(application),
                                   GTK_STYLE_PROVIDER_PRIORITY_APPLICATION);
    g_object_unref(application);

    /* Startup can map a panel without calling gtk_window_move. */
    gtk_widget_show(panel);
    g_assert_true(gtk_style_context_has_class(context, class));
    g_assert_false(gtk_style_context_has_class(gtk_widget_get_style_context(child), class));

    cairo_surface_t *image = cairo_image_surface_create(CAIRO_FORMAT_ARGB32, 180, 52);
    cairo_t *cr = cairo_create(image);
    gtk_render_background(context, cr, 0, 0, 180, 52);
    gtk_render_frame(context, cr, 0, 0, 180, 52);
    check_color(pixel(image, 90, 24), fill);
    if (id == 2) {
        g_assert_cmphex(pixel(image, 0, 0), ==, 0); /* no painted outer corner */
        g_assert_cmphex(pixel(image, 90, 0), !=, fill); /* visible border */
    } else {
        check_color(pixel(image, 0, 0), fill); /* flat top-bar corner */
    }
    cairo_destroy(cr);
    cairo_surface_destroy(image);
    gtk_widget_destroy(panel);
}

int main(int argc, char **argv) {
    gtk_init(&argc, &argv);
    g_assert_cmpint(argc, ==, 2);
    GtkCssProvider *user = gtk_css_provider_new();
    GError *error = NULL;
    gtk_css_provider_load_from_path(user, argv[1], &error);
    g_assert_no_error(error);
    gtk_style_context_add_provider_for_screen(gdk_screen_get_default(),
        GTK_STYLE_PROVIDER(user), GTK_STYLE_PROVIDER_PRIORITY_USER);
    g_object_unref(user);
    check_panel(1, "ubroid-topbar", 0xe6120e17);
    check_panel(2, "ubroid-dock", 0xe015121a);

    GtkWidget *ordinary = gtk_window_new(GTK_WINDOW_TOPLEVEL);
    gtk_widget_show(ordinary);
    GtkStyleContext *context = gtk_widget_get_style_context(ordinary);
    g_assert_false(gtk_style_context_has_class(context, "ubroid-dock"));
    g_assert_false(gtk_style_context_has_class(context, "ubroid-topbar"));
    gtk_widget_destroy(ordinary);
    return 0;
}
