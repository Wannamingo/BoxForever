/* Standalone Android regression test for the front-change wait. It includes
 * display.c to exercise its real front transitions without creating Vulkan resources. */
#include "hw/xbox/hle/vk/display.c"

HleHitchThr g_hitch_thr[HLE_HT_N];
__thread int8_t t_hitch = -1;
bool g_hitch_on;

void hle_log(const char *tag, const char *format, ...) {(void)tag; (void)format;}
void hle_frame_trace(const char *event, const char *format, ...) {(void)event; (void)format;}

#define MS 1000000ull
#define CHECK(expr) do { \
    if (!(expr)) { fprintf(stderr, "%s:%d: %s\n", __FILE__, __LINE__, #expr); exit(1); } \
} while (0)

void hle_hitch_frame(uint32_t id, int stage)
{
    (void)id;
    (void)stage;
}

static void publish_frame(int slot, uint32_t id)
{
    hle_mutex_lock(&g_disp.lock);
    HleDispSlot *frame = &g_disp.s[slot];
    frame->img = (VkImage)(uintptr_t)1;
    frame->state = SLOT_READY;
    frame->swap_id = id;
    to_front(slot, id);
    hle_mutex_unlock(&g_disp.lock);
}

static void *send_next_frame(void *ignored)
{
    (void)ignored;
    usleep(25000);
    publish_frame(1, 23);
    return NULL;
}

static void *repeat_frame(void *ignored)
{
    (void)ignored;
    hle_mutex_lock(&g_disp.lock);
    to_front(1, 23);
    hle_cond_signal(&g_disp.front_changed);  /* spurious wake with the same front */
    hle_mutex_unlock(&g_disp.lock);
    return NULL;
}

int main(void)
{
    CHECK(!hle_disp_wait_for_front(false, 0, 0, hle_now_ns() + 10 * MS));
    puts("PASS idle before display setup");
    hle_disp_setup();
    CHECK(!hle_disp_wait_for_front(false, 0, 0, hle_now_ns() + 10 * MS));
    publish_frame(0, 21);
    CHECK(hle_disp_wait_for_front(false, 0, 0, hle_now_ns()));
    puts("PASS first front, including a publish before the wait");

    uint32_t gen, swap;
    CHECK(hle_disp_front(&gen, &swap) && swap == 21);
    publish_frame(1, 22);
    CHECK(hle_disp_wait_for_front(true, gen, swap, hle_now_ns()));
    puts("PASS no lost wake between unchanged check and wait");

    pthread_t producer;
    CHECK(pthread_create(&producer, NULL, send_next_frame, NULL) == 0);
    CHECK(hle_disp_wait_for_front(true, gen, 22, hle_now_ns() + 2000 * MS));
    CHECK(pthread_join(producer, NULL) == 0);
    CHECK(hle_disp_front(&gen, &swap) && swap == 23);
    puts("PASS new front on another thread wakes the presenter");

    CHECK(pthread_create(&producer, NULL, repeat_frame, NULL) == 0);
    const uint64_t deadline = hle_now_ns() + 25 * MS;
    CHECK(!hle_disp_wait_for_front(true, gen, 23, deadline));
    CHECK((uint64_t)hle_now_ns() >= deadline);
    CHECK(pthread_join(producer, NULL) == 0);
    puts("PASS unchanged and spurious notification wait until the deadline");

    hle_mutex_lock(&g_disp.lock);
    g_disp.gen++;
    hle_cond_signal(&g_disp.front_changed);
    hle_mutex_unlock(&g_disp.lock);
    CHECK(hle_disp_wait_for_front(true, gen, 23, hle_now_ns()));
    puts("PASS display generation changes with the same swap id");
    hle_mutex_lock(&g_disp.lock);
    for (int i = 0; i < HLE_DISP_SLOTS; i++) g_disp.s[i].state = SLOT_FREE;
    hle_mutex_unlock(&g_disp.lock);
    CHECK(!hle_disp_front(&gen, &swap));
    hle_mutex_lock(&g_disp.lock);
    g_disp.gen++;
    hle_cond_signal(&g_disp.front_changed);
    hle_mutex_unlock(&g_disp.lock);
    CHECK(hle_disp_wait_for_front(false, gen, 0, hle_now_ns()));
    puts("PASS generation change with no front");
    hle_disp_present_late(true);
    CHECK(!hle_disp_present(24));
    CHECK(hle_disp_begin_write(24, 1, false) >= 0);
    CHECK(hle_disp_front(&gen, &swap) && swap == 24);
    puts("PASS late present publishes at write");
}
