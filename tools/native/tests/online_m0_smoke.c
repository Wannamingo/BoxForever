/* Runs two copies of the real backend without an Xbox title. After both
 * peers have received test frames up to the NIC's maximum size, wait so
 * that the counterpart can reach the same condition before we exit. */
#include "native/net/net.h"

#include <juice/juice.h>
#include <poll.h>
#include <stdarg.h>
#include <stdio.h>
#include <string.h>
#include <time.h>
#include <unistd.h>

static NcNetConfig config;
static uint8_t mac[6] = { 2, 0, 0, 0, 0, 0 };
static uint8_t received;
static uint8_t expected_peer;
static unsigned verified_frames, foreign_frames;

const NcNetConfig *nc_net_config(void)
{
    return &config;
}

bool nc_net_mac(uint8_t guest_mac[6])
{
    memcpy(guest_mac, mac, sizeof(mac));
    return true;
}

void nc_net_deliver(const uint8_t *frame, size_t length)
{
    if (frame[0] != 0xff || frame[6] != 2 || frame[11] == mac[5] ||
        frame[12] != 0x88 || frame[13] != 0xb5) {
        return;
    }
    for (size_t i = 14; i < length; i++) {
        if (frame[i] != (uint8_t)(i ^ frame[11])) {
            return;
        }
    }
    if (frame[11] != expected_peer) {
        foreign_frames++;
        return;
    }
    verified_frames++;
    received |= (length == 60 ? 1 : length == NC_NET_FRAME_MAX ? 2 : 0);
}

void nc_log(const char *tag, const char *format, ...)
{
    va_list args;
    va_start(args, format);
    fprintf(stderr, "%s: ", tag);
    vfprintf(stderr, format, args);
    fputc('\n', stderr);
    va_end(args);
}

static void transmit(size_t length)
{
    uint8_t frame[NC_NET_FRAME_MAX] = { 0xff, 0xff, 0xff, 0xff, 0xff, 0xff };
    memcpy(frame + 6, mac, sizeof(mac));
    frame[12] = 0x88;
    frame[13] = 0xb5;
    for (size_t i = 14; i < length; i++) {
        frame[i] = (uint8_t)(i ^ mac[5]);
    }
    nc_net_online_m0.input(frame, length);
}

static void pump(void)
{
    struct pollfd fd;
    int timeout = 250;
    const int count = nc_net_online_m0.fill(&fd, 1, &timeout);
    poll(&fd, (nfds_t)count, timeout);
    nc_net_online_m0.poll(&fd, count);
    transmit(60);
    transmit(NC_NET_FRAME_MAX);
}

static unsigned time_ms(void)
{
    struct timespec now;
    clock_gettime(CLOCK_MONOTONIC, &now);
    return (unsigned)(now.tv_sec * 1000ull + now.tv_nsec / 1000000);
}

static int isolation_run(unsigned duration_ms)
{
    const unsigned start = time_ms();
    unsigned ready = 0, last = start;
    while (time_ms() - start < duration_ms + 27000 && !foreign_frames) {
        pump();
        const unsigned now = time_ms();
        if (received == 3 && !ready) {
            ready = now;
        }
        if (now - last >= 1000) {
            printf("sample elapsed_ms=%u peer=%u rx=%u foreign=%u\n",
                   now - start, expected_peer, verified_frames, foreign_frames);
            fflush(stdout);
            last = now;
        }
        if (ready && now - ready >= duration_ms) {
            break;
        }
        usleep(30000);
    }
    if (received != 3 || foreign_frames || !ready || time_ms() - ready < duration_ms) {
        fprintf(stderr, "FAIL: missing frame sizes or foreign frames, mask=%u foreign=%u\n",
                received, foreign_frames);
        return 1;
    }
    printf("PASS: peer %u only, both Ethernet frame sizes, %u frames\n", expected_peer, verified_frames);
    return 0;
}

static int local_relay(void)
{
    /* This fixture is reachable only from the same Android device. */
    juice_server_credentials_t credentials = {
        .username = "boxforever-local-smoke", .password = "boxforever-local-smoke",
        .allocations_quota = 2,
    };
    const juice_server_config_t relay = {
        .credentials = &credentials, .credentials_count = 1,
        .max_allocations = 2, .max_peers = 8, .bind_address = "127.0.0.1",
        .port = 0, .realm = "boxforever-local-smoke",
    };
    juice_server_t *server = juice_server_create(&relay);
    if (!server) {
        return 1;
    }
    printf("%u\n", (unsigned)juice_server_get_port(server));
    fflush(stdout);
    sleep(55);
    juice_server_destroy(server);
    return 0;
}

int main(int argc, char **argv)
{
    if (argc == 2 && !strcmp(argv[1], "--loopback-relay")) {
        return local_relay();
    }
    const bool recovery = argc == 5 && !strcmp(argv[4], "recovery");
    const bool isolation = argc == 4 || recovery;
    if ((argc != 3 && !isolation) || strlen(argv[1]) >= sizeof(config.online_m0_dir) ||
        strlen(argv[2]) != 1 || argv[2][0] < '1' || argv[2][0] > (isolation ? '4' : '2') ||
        (isolation && (strlen(argv[3]) != 1 || argv[3][0] < '1' || argv[3][0] > '4' ||
                       argv[2][0] == argv[3][0]))) {
        fprintf(stderr, "usage: online_m0_smoke SESSION_DIRECTORY 1|2 [EXPECTED_PEER [recovery]]\n");
        return 2;
    }
    strcpy(config.online_m0_dir, argv[1]);
    mac[5] = (uint8_t)(argv[2][0] - '0');
    expected_peer = isolation ? (uint8_t)(argv[3][0] - '0') : (uint8_t)(3 - mac[5]);
    if (!nc_net_online_m0.init()) {
        return 1;
    }
    if (isolation) {
        return isolation_run(recovery ? 65000 : 18000);
    }
    unsigned complete = 0;
    for (unsigned i = 0; i < 240; i++) {
        pump();
        if (received == 3 && ++complete >= 16) {
            puts("PASS: verified 60-byte and 1536-byte guest frames");
            return 0;
        }
    }
    fprintf(stderr, "missing verified frames (mask=%u)\n", received);
    return 1;
}
