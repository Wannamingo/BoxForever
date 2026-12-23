/* Runs copies of the real backend without an Xbox title. After the
 * peers have received test frames up to the NIC's maximum size, wait so
 * that the counterpart can reach the same condition before we exit. */
#include "native/net/net.h"

#include <juice/juice.h>
#include <arpa/inet.h>
#include <fcntl.h>
#include <poll.h>
#include <stdarg.h>
#include <stdatomic.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>

static NcNetConfig config;
static uint8_t mac[6] = { 2, 0, 0, 0, 0, 0 };
static uint8_t received[4];
static unsigned expected_peers, complete_peers;
static uint8_t expected_peer;
static unsigned verified_frames, foreign_frames;
static uint16_t turn_only_port;
static atomic_uint blocked_datagrams;

ssize_t __real_sendto(int fd, const void *data, size_t size, int flags,
                      const struct sockaddr *address, socklen_t address_size);

static bool loopback_turn(const struct sockaddr *address, socklen_t size)
{
    if (!address || size < sizeof(address->sa_family)) {
        return false;
    }
    if (address->sa_family == AF_INET && size >= sizeof(struct sockaddr_in)) {
        const struct sockaddr_in *v4 = (const struct sockaddr_in *)address;
        return v4->sin_addr.s_addr == htonl(INADDR_LOOPBACK) && v4->sin_port == turn_only_port;
    }
    if (address->sa_family == AF_INET6 && size >= sizeof(struct sockaddr_in6)) {
        const struct sockaddr_in6 *v6 = (const struct sockaddr_in6 *)address;
        const uint8_t loopback[4] = { 127, 0, 0, 1 };
        return v6->sin6_port == turn_only_port && IN6_IS_ADDR_V4MAPPED(&v6->sin6_addr) &&
               !memcmp(v6->sin6_addr.s6_addr + 12, loopback, sizeof(loopback));
    }
    return false;
}

/* Dropping outbound peer UDP models a path that silently drops ICE checks.
 * Leave libjuice's zero-byte local wakeups alone. The relay runs separately. */
ssize_t __wrap_sendto(int fd, const void *data, size_t size, int flags,
                      const struct sockaddr *address, socklen_t address_size)
{
    if (turn_only_port && size && !loopback_turn(address, address_size)) {
        if (atomic_fetch_add_explicit(&blocked_datagrams, 1, memory_order_relaxed) == 0) {
            fputs("test network: blocked non-TURN UDP\n", stderr);
        }
        return (ssize_t)size;
    }
    return __real_sendto(fd, data, size, flags, address, address_size);
}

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
    const unsigned source = frame[11];
    if (source < 1 || source > 4 || !(expected_peers & (1u << (source - 1)))) {
        foreign_frames++;
        return;
    }
    verified_frames++;
    uint8_t *sizes = &received[source - 1];
    const uint8_t before = *sizes;
    *sizes |= (length == 60 ? 1 : length == NC_NET_FRAME_MAX ? 2 : 0);
    if (before != *sizes && *sizes == 3) {
        complete_peers |= 1u << (source - 1);
        printf("peer %u received both Ethernet frame sizes\n", source);
        fflush(stdout);
    }
}

void nc_log(const char *tag, const char *format, ...)
{
    va_list args;
    va_start(args, format);
    flockfile(stderr);
    fprintf(stderr, "%s: ", tag);
    vfprintf(stderr, format, args);
    fputc('\n', stderr);
    funlockfile(stderr);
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
    struct pollfd fds[3];
    int timeout = 250;
    const int count = nc_net_online_m0.fill(fds, 3, &timeout);
    poll(fds, (nfds_t)count, timeout);
    nc_net_online_m0.poll(fds, count);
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
        if (complete_peers == expected_peers && !ready) {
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
    if (complete_peers != expected_peers || foreign_frames || !ready || time_ms() - ready < duration_ms) {
        fprintf(stderr, "FAIL: missing frame sizes or foreign frames, mask=%u foreign=%u\n",
                complete_peers, foreign_frames);
        return 1;
    }
    printf("PASS: peer %u only, both Ethernet frame sizes, %u frames\n", expected_peer, verified_frames);
    return 0;
}

static int mesh_run(void)
{
    const unsigned start = time_ms();
    bool ready = false;
    char marker[sizeof(config.online_m0_dir) + 32], finish[sizeof(marker)];
    snprintf(marker, sizeof(marker), "%s/frames-verified", config.online_m0_dir);
    snprintf(finish, sizeof(finish), "%s/finish", config.online_m0_dir);
    while (time_ms() - start < 30000 && !foreign_frames) {
        pump();
        if (!ready && complete_peers == expected_peers) {
            const int fd = open(marker, O_WRONLY | O_CLOEXEC | O_CREAT | O_EXCL, 0600);
            if (fd < 0) {
                fputs("FAIL: could not record mesh frame completion\n", stderr);
                return 1;
            }
            close(fd);
            ready = true;
        }
        if (ready && !access(finish, F_OK)) {
            printf("PASS: verified all three peers, both Ethernet frame sizes, %u frames\n", verified_frames);
            fflush(stdout);
            return 0;
        }
        usleep(30000);
    }
    fprintf(stderr, "FAIL: mesh peer mask=%u expected=%u foreign=%u\n",
            complete_peers, expected_peers, foreign_frames);
    return 1;
}

static int local_relay(unsigned allocations)
{
    /* This fixture is reachable only from the same Android device. */
    juice_server_credentials_t credentials = {
        .username = "boxforever-local-smoke", .password = "boxforever-local-smoke",
        .allocations_quota = allocations,
    };
    const juice_server_config_t relay = {
        .credentials = &credentials, .credentials_count = 1,
        .max_allocations = allocations, .max_peers = allocations * 4, .bind_address = "127.0.0.1",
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
        return local_relay(2);
    }
    if (argc == 2 && !strcmp(argv[1], "--mesh-loopback-relay")) {
        return local_relay(12);
    }
    const char *restriction = getenv("BF_SMOKE_TURN_ONLY_PORT");
    if (restriction) {
        char *end;
        const unsigned long port = strtoul(restriction, &end, 10);
        if (*end || !port || port > UINT16_MAX) {
            fputs("Invalid test TURN port\n", stderr);
            return 2;
        }
        turn_only_port = htons((uint16_t)port);
    }
    const bool recovery = argc == 5 && !strcmp(argv[4], "recovery");
    const bool mesh = argc == 4 && !strcmp(argv[3], "mesh");
    const bool isolation = (argc == 4 && !mesh) || recovery;
    if ((argc != 3 && !isolation && !mesh) || strlen(argv[1]) >= sizeof(config.online_m0_dir) ||
        strlen(argv[2]) != 1 || argv[2][0] < '1' || argv[2][0] > (isolation || mesh ? '4' : '2') ||
        (isolation && (strlen(argv[3]) != 1 || argv[3][0] < '1' || argv[3][0] > '4' ||
                       argv[2][0] == argv[3][0]))) {
        fprintf(stderr, "usage: online_m0_smoke SESSION_DIRECTORY PLAYER [mesh|EXPECTED_PEER [recovery]]\n");
        return 2;
    }
    strcpy(config.online_m0_dir, argv[1]);
    mac[5] = (uint8_t)(argv[2][0] - '0');
    if (mesh) {
        expected_peers = 15u & ~(1u << (mac[5] - 1));
    } else {
        expected_peer = isolation ? (uint8_t)(argv[3][0] - '0') : (uint8_t)(3 - mac[5]);
        expected_peers = 1u << (expected_peer - 1);
    }
    if (!nc_net_online_m0.init()) {
        return 1;
    }
    if (isolation) {
        return isolation_run(recovery ? 65000 : 18000);
    }
    if (mesh) {
        const int result = mesh_run();
        nc_net_online_close();
        return result;
    }
    unsigned complete = 0;
    for (unsigned i = 0; i < 240; i++) {
        pump();
        if (complete_peers == expected_peers && ++complete >= 16) {
            if (turn_only_port) {
                printf("test network: %u non-TURN UDP datagrams blocked\n",
                       atomic_load_explicit(&blocked_datagrams, memory_order_relaxed));
            }
            puts("PASS: verified 60-byte and 1536-byte guest frames");
            return 0;
        }
    }
    fprintf(stderr, "missing verified frames (mask=%u)\n", complete_peers);
    return 1;
}
