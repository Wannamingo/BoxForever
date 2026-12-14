/* Exercise the real LAN backend with lossy broadcast delivery. The host
 * socket is bound but send/receive and time are deterministic: only one
 * peer announcement arrives; subsequent discovery must work by unicast. */
#include "native/net/net.h"
#include <arpa/inet.h>
#include <errno.h>
#include <poll.h>
#include <stdarg.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <time.h>
#include <unistd.h>

#define CHECK(condition) do { if (!(condition)) { \
    fprintf(stderr, "FAIL line %d: %s\n", __LINE__, #condition); exit(1); \
} } while (0)

static NcNetConfig config;
static const uint8_t own_mac[6] = {2, 0, 0, 0, 0, 1};
static const uint8_t peer_mac[6] = {2, 0, 0, 0, 0, 2};
static time_t clock_s = 1000;
static unsigned output_count, delivered;
static struct Packet {
    struct sockaddr_in at;
    size_t size;
    uint8_t data[NC_NET_FRAME_MAX];
} output[16], incoming;
static bool incoming_ready;

const NcNetConfig *nc_net_config(void) { return &config; }
bool nc_net_mac(uint8_t mac[6]) { memcpy(mac, own_mac, 6); return true; }
void nc_net_twin(uint32_t ip) { (void)ip; }
void nc_net_deliver(const uint8_t *frame, size_t size) {
    CHECK(size >= 14 && frame[12] != 0x88);
    delivered++;
}
void nc_log(const char *tag, const char *format, ...) {
    (void)tag; (void)format;
}

static time_t test_time(time_t *out) {
    if (out) *out = clock_s;
    return clock_s;
}
static ssize_t test_sendto(int fd, const void *buf, size_t size, int flags,
                           const struct sockaddr *to, socklen_t address_size) {
    (void)fd; (void)flags;
    CHECK(address_size == sizeof(struct sockaddr_in));
    CHECK(output_count < 16 && size <= NC_NET_FRAME_MAX);
    struct Packet *packet = &output[output_count++];
    packet->at = *(const struct sockaddr_in *)to;
    packet->size = size;
    memcpy(packet->data, buf, size);
    return (ssize_t)size;
}
static ssize_t test_recvfrom(int fd, void *buf, size_t size, int flags,
                             struct sockaddr *from, socklen_t *address_size) {
    (void)fd; (void)flags;
    if (!incoming_ready) { errno = EAGAIN; return -1; }
    CHECK(size >= incoming.size && *address_size >= sizeof(incoming.at));
    memcpy(buf, incoming.data, incoming.size);
    memcpy(from, &incoming.at, sizeof(incoming.at));
    *address_size = sizeof(incoming.at);
    incoming_ready = false;
    return (ssize_t)incoming.size;
}

#define time test_time
#define sendto test_sendto
#define recvfrom test_recvfrom
#ifndef LAN_SOURCE
#define LAN_SOURCE "native/net/lan.c"
#endif
#include LAN_SOURCE
#undef time
#undef sendto
#undef recvfrom

static unsigned copies_to(uint32_t ip, uint16_t port) {
    unsigned count = 0;
    for (unsigned i = 0; i < output_count; i++)
        count += output[i].at.sin_addr.s_addr == ip && output[i].at.sin_port == port;
    return count;
}
static void poll_input(void) {
    struct pollfd fd;
    int timeout = 1000;
    CHECK(nc_net_lan.fill(&fd, 1, &timeout) == 1);
    fd.revents = incoming_ready ? POLLIN : 0;
    nc_net_lan.poll(&fd, 1);
}
static void peer_hello(void) {
    incoming = (struct Packet){ .at = {
        .sin_family = AF_INET, .sin_port = htons(3075),
        .sin_addr.s_addr = inet_addr("10.2.0.2") }, .size = 60 };
    memset(incoming.data, 0xff, 6);
    memcpy(incoming.data + 6, peer_mac, 6);
    incoming.data[12] = 0x88; incoming.data[13] = 0xb5;
    memcpy(incoming.data + 14, "hakuX hello", 11);
    incoming_ready = true;
    poll_input();
}
int main(void) {
    config.lan_bcast = inet_addr("10.2.0.255");
    config.lan_mask = inet_addr("255.255.255.0");
    CHECK(nc_net_lan.init());

    /* No named peers, no guest traffic: advertise anyway. */
    poll_input();
    CHECK(output_count == 1);
    CHECK(copies_to(config.lan_bcast, 0) == 1);
    CHECK(output[0].size == 60 && output[0].data[12] == 0x88);
    CHECK(delivered == 0);

    /* A single incoming broadcast bootstraps the reverse direction. */
    output_count = 0;
    peer_hello();
    const uint32_t peer_ip = inet_addr("10.2.0.2");
    CHECK(output_count == 1 && copies_to(peer_ip, htons(3075)) == 1);
    CHECK(delivered == 0);              /* hello is transport-only */
    output_count = 0;
    peer_hello();
    CHECK(output_count == 0);           /* no hello reply loop */

    uint8_t frame[NC_NET_FRAME_MAX];
    for (unsigned i = 0; i < sizeof(frame); i++) frame[i] = (uint8_t)i;
    memset(frame, 0xff, 6);
    memcpy(frame + 6, own_mac, 6);
    frame[12] = 8; frame[13] = 0;
    nc_net_lan.input(frame, sizeof(frame));
    CHECK(output_count == 2);
    CHECK(copies_to(config.lan_bcast, 0) == 1);
    CHECK(copies_to(peer_ip, htons(3075)) == 1);
    CHECK(output[1].size == sizeof(frame) && !memcmp(output[1].data, frame, sizeof(frame)));

    /* A known unicast stays unicast, and named+learned is not sent twice. */
    output_count = 0;
    memcpy(frame, peer_mac, 6);
    nc_net_lan.input(frame, 60);
    CHECK(output_count == 1 && copies_to(peer_ip, htons(3075)) == 1);
    config.npeers = 1; config.peer_ip[0] = peer_ip; config.peer_port[0] = 3075;
    output_count = 0;
    memset(frame, 0xff, 6);
    nc_net_lan.input(frame, 60);
    CHECK(output_count == 2 && copies_to(peer_ip, htons(3075)) == 1);

    /* Continue announcing during silence; stale learned endpoints expire. */
    config.npeers = 0;
    output_count = 0;
    clock_s += 3;
    poll_input();
    CHECK(output_count == 2 && copies_to(peer_ip, htons(3075)) == 1);
    output_count = 0;
    clock_s += 301;
    nc_net_lan.input(frame, 60);
    CHECK(output_count == 1 && copies_to(peer_ip, htons(3075)) == 0);
    puts("PASS: automatic hello, one-way discovery, local flood, frame integrity, no reply loop, named-peer dedup, unicast and expiry");
    return 0;
}
