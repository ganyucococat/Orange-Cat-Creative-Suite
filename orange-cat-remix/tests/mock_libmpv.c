/* Mock libmpv for Linux tests: implements the client-API slice
 * mpv_player.py uses, records options/commands/properties to the
 * file named by MOCK_MPV_LOG, and synthesises events:
 * loadfile -> FILE_LOADED + pause/time-pos property changes;
 * seek -> time-pos change; pause property -> pause change. */
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <stdint.h>
#include <pthread.h>
#include <unistd.h>

typedef struct { int event_id; int error; uint64_t reply; void *data; } ev_t;
typedef struct { const char *name; int format; void *data; } prop_t;

static pthread_mutex_t lock = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t cond = PTHREAD_COND_INITIALIZER;
static ev_t queue[64]; static int qh = 0, qt = 0;
static double time_pos = 0; static int pause_flag = 1;
static prop_t prop_storage; static double prop_double; static int prop_int;

static void logline(const char *kind, const char *a, const char *b) {
    const char *path = getenv("MOCK_MPV_LOG");
    if (!path) return;
    FILE *f = fopen(path, "a");
    if (f) { fprintf(f, "%s %s %s\n", kind, a ? a : "", b ? b : ""); fclose(f); }
}
static void push(int id, void *data) {
    pthread_mutex_lock(&lock);
    queue[qt].event_id = id; queue[qt].error = 0;
    queue[qt].reply = 0; queue[qt].data = data;
    qt = (qt + 1) % 64;
    pthread_cond_signal(&cond);
    pthread_mutex_unlock(&lock);
}
static void push_prop(const char *name, int format) {
    /* Single storage slot is fine: tests drain events promptly and
     * the wrapper copies values out in the event thread. To avoid
     * overwrite races we serialise through a short sleep in push. */
    prop_storage.name = name; prop_storage.format = format;
    if (format == 5) { prop_double = time_pos; prop_storage.data = &prop_double; }
    else { prop_int = pause_flag; prop_storage.data = &prop_int; }
    push(22, &prop_storage);
    usleep(2000);
}

void *mpv_create(void) { logline("create", "", ""); return (void *)0x1234; }
int mpv_initialize(void *h) { (void)h; logline("initialize", "", ""); return 0; }
void mpv_terminate_destroy(void *h) { (void)h; logline("destroy", "", ""); push(1, NULL); }
unsigned long mpv_client_api_version(void) { return (2UL << 16) | 5; }
const char *mpv_error_string(int rc) { (void)rc; return "mock error"; }
int mpv_set_option_string(void *h, const char *n, const char *v) {
    (void)h; logline("option", n, v); return 0;
}
int mpv_set_property_string(void *h, const char *n, const char *v) {
    (void)h; logline("property", n, v);
    if (!strcmp(n, "pause")) {
        pause_flag = !strcmp(v, "yes");
        push_prop("pause", 3);
    }
    return 0;
}
int mpv_command(void *h, const char **args) {
    (void)h;
    char buf[1024] = "";
    for (int i = 0; args[i]; i++) { strcat(buf, args[i]); strcat(buf, "|"); }
    logline("command", buf, "");
    if (!strcmp(args[0], "loadfile")) {
        time_pos = 0;
        push(8, NULL);            /* FILE_LOADED */
        push_prop("pause", 3);
        push_prop("time-pos", 5);
    } else if (!strcmp(args[0], "seek")) {
        time_pos = atof(args[1]);
        push_prop("time-pos", 5);
    }
    return 0;
}
int mpv_observe_property(void *h, uint64_t id, const char *n, int fmt) {
    (void)h; (void)id; (void)fmt; logline("observe", n, ""); return 0;
}
ev_t *mpv_wait_event(void *h, double timeout) {
    (void)h;
    static ev_t none = {0, 0, 0, NULL};
    pthread_mutex_lock(&lock);
    if (qh == qt) {
        struct timespec ts; clock_gettime(CLOCK_REALTIME, &ts);
        ts.tv_nsec += (long)(timeout * 1e9);
        if (ts.tv_nsec >= 1000000000L) { ts.tv_sec++; ts.tv_nsec -= 1000000000L; }
        pthread_cond_timedwait(&cond, &lock, &ts);
    }
    if (qh == qt) { pthread_mutex_unlock(&lock); return &none; }
    static ev_t out;
    out = queue[qh]; qh = (qh + 1) % 64;
    pthread_mutex_unlock(&lock);
    return &out;
}
