/* Runs two copies of the real backend without an Xbox title. After both
 * peers have received test frames up to the NIC's maximum size, wait so
 * that the counterpart can reach the same condition before we exit. */
#include "native/net/net.h"

#include <juice/juice.h>
#include <poll.h>
#include <stdarg.h>
#include <stdio.h>
#include <string.h>
#include <unistd.h>

static NcNetConfig config;
static uint8_t mac[6] = { 2, 0, 0, 0, 0, 0 };
static uint8_t received;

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
    if (argc != 3 || strlen(argv[1]) >= sizeof(config.online_m0_dir) ||
        (strcmp(argv[2], "1") && strcmp(argv[2], "2"))) {
        fprintf(stderr, "usage: online_m0_smoke SESSION_DIRECTORY 1|2\n");
        return 2;
    }
    strcpy(config.online_m0_dir, argv[1]);
    mac[5] = (uint8_t)(argv[2][0] - '0');
    if (!nc_net_online_m0.init()) {
        return 1;
    }
    unsigned complete = 0;
    for (unsigned i = 0; i < 240; i++) {
        struct pollfd fd;
        int timeout = 250;
        const int count = nc_net_online_m0.fill(&fd, 1, &timeout);
        poll(&fd, (nfds_t)count, timeout);
        nc_net_online_m0.poll(&fd, count);
        transmit(60);
        transmit(NC_NET_FRAME_MAX);
        if (received == 3 && ++complete >= 16) {
            puts("PASS: verified 60-byte and 1536-byte guest frames");
            return 0;
        }
    }
    fprintf(stderr, "missing verified frames (mask=%u)\n", received);
    return 1;
}
