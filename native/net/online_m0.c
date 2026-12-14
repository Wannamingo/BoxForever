/* Two-device System Link. The trusted controller exchanges SDP out of process
 * while the game sends frames over one DTLS data channel. */
#include "native/net/net.h"
#include "native/core/nc.h"

#include <rtc/rtc.h>

#include <errno.h>
#include <fcntl.h>
#include <poll.h>
#include <stdatomic.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <time.h>
#include <unistd.h>

#define M0_LOG "hakuX-online-m0"
#define M0_PAYLOAD (1 + NC_NET_FRAME_MAX)
#define M0_SDP_LIMIT 32768
#define M0_BUFFER_LIMIT (64 * 1024)
#define M0_PROBE_SIZE 9
#define M0_RTT_SAMPLES 60
#define M0_IDLE 0
#define M0_DIRECT 1
#define M0_RELAY 2
#define M0_RETRY_DELAY_MS 5000

enum M0Message { M0_ETHERNET, M0_PING, M0_PONG };

static struct {
    int dir, peer, channel, queue[2];
    bool offer, remote_attempted, local_written, twin, connected, retry_requested;
    bool managed, revoked;
    unsigned generation;
    atomic_uint gathered_generation;
    atomic_uint received_dropped;
    unsigned route;
    uint64_t next_check, next_summary, next_probe, probe_at, sequence, down_since;
    uint64_t sent, received, dropped, probe_count, probe_lost, probe_ok;
    unsigned rtt[M0_RTT_SAMPLES], previous_rtt;
    double jitter;
} m0 = { .dir = -1, .peer = -1, .channel = -1, .queue = { -1, -1 } };

static uint64_t now_ms(void)
{
    struct timespec now;
    clock_gettime(CLOCK_MONOTONIC, &now);
    return (uint64_t)now.tv_sec * 1000 + now.tv_nsec / 1000000;
}

/* -2 means not supplied yet; -1 is an invalid or unreadable file. */
static int read_file(const char *name, char *out, size_t cap)
{
    const int fd = openat(m0.dir, name, O_RDONLY | O_CLOEXEC | O_NOFOLLOW | O_NONBLOCK);
    if (fd < 0) {
        return errno == ENOENT ? -2 : -1;
    }
    struct stat st;
    if (fstat(fd, &st) || !S_ISREG(st.st_mode) || st.st_size <= 0 ||
        (uint64_t)st.st_size >= cap) {
        close(fd);
        return -1;
    }
    size_t read_bytes = 0;
    while (read_bytes < (size_t)st.st_size) {
        const ssize_t n = read(fd, out + read_bytes, (size_t)st.st_size - read_bytes);
        if (n < 0 && errno == EINTR) {
            continue;
        }
        if (n <= 0) {
            close(fd);
            return -1;
        }
        read_bytes += (size_t)n;
    }
    close(fd);
    if (memchr(out, '\0', read_bytes)) {
        return -1;
    }
    out[read_bytes] = '\0';
    return (int)read_bytes;
}

static int read_line(const char *name, char *out, size_t cap)
{
    int n = read_file(name, out, cap);
    if (n < 0) {
        return n;
    }
    while (n && (out[n - 1] == '\r' || out[n - 1] == '\n')) {
        out[--n] = '\0';
    }
    return n && !strpbrk(out, " \t\r\n") ? n : -1;
}

static bool publish_description(void)
{
    const char *path = m0.generation == 1 ? "local.sdp" : "local.retry.sdp";
    const char *temporary = m0.generation == 1 ? "local.sdp.tmp" : "local.retry.sdp.tmp";
    char sdp[M0_SDP_LIMIT];
    const int len = rtcGetLocalDescription(m0.peer, sdp, sizeof(sdp));
    if (len <= 1 || len > (int)sizeof(sdp) || sdp[len - 1] != '\0') {
        return false;
    }
    const int fd = openat(m0.dir, temporary,
                          O_WRONLY | O_CLOEXEC | O_NOFOLLOW | O_CREAT | O_EXCL, 0600);
    if (fd < 0) {
        return false;
    }
    int written = 0;
    while (written < len - 1) {
        const ssize_t n = write(fd, sdp + written, (size_t)(len - 1 - written));
        if (n < 0 && errno == EINTR) {
            continue;
        }
        if (n <= 0) {
            break;
        }
        written += (int)n;
    }
    const bool closed = close(fd) == 0;
    if (closed && written == len - 1 && !renameat(m0.dir, temporary, m0.dir, path)) {
        return true;
    }
    unlinkat(m0.dir, temporary, 0);
    return false;
}

static void gathering(int peer, rtcGatheringState state, void *opaque)
{
    if (state == RTC_GATHERING_COMPLETE) {
        const unsigned generation = (unsigned)(uintptr_t)opaque;
        unsigned gathered = atomic_load(&m0.gathered_generation);
        while (gathered < generation &&
               !atomic_compare_exchange_weak(&m0.gathered_generation, &gathered, generation)) {
        }
    }
}

static void peer_state(int peer, rtcState state, void *opaque)
{
    static const char *const names[] = {
        [RTC_NEW] = "new", [RTC_CONNECTING] = "connecting", [RTC_CONNECTED] = "connected",
        [RTC_DISCONNECTED] = "disconnected", [RTC_FAILED] = "failed", [RTC_CLOSED] = "closed",
    };
    if ((unsigned)state < sizeof(names) / sizeof(*names) && names[state]) {
        nc_log(M0_LOG, "transport gen=%u peer=%s", (unsigned)(uintptr_t)opaque, names[state]);
    }
}

static void ice_state(int peer, rtcIceState state, void *opaque)
{
    static const char *const names[] = {
        [RTC_ICE_NEW] = "new", [RTC_ICE_CHECKING] = "checking", [RTC_ICE_CONNECTED] = "connected",
        [RTC_ICE_COMPLETED] = "completed", [RTC_ICE_DISCONNECTED] = "disconnected",
        [RTC_ICE_FAILED] = "failed", [RTC_ICE_CLOSED] = "closed",
    };
    if ((unsigned)state < sizeof(names) / sizeof(*names) && names[state]) {
        nc_log(M0_LOG, "transport gen=%u ice=%s", (unsigned)(uintptr_t)opaque, names[state]);
    }
}

static void channel_open(int channel, void *opaque)
{
    nc_log(M0_LOG, "transport gen=%u channel=open", (unsigned)(uintptr_t)opaque);
}

static void channel_closed(int channel, void *opaque)
{
    nc_log(M0_LOG, "transport gen=%u channel=closed", (unsigned)(uintptr_t)opaque);
}

static void message(int channel, const char *data, int size, void *opaque)
{
    if (size <= 0 || size > M0_PAYLOAD) {
        return;
    }
    uint8_t packet[1 + M0_PAYLOAD] = { (uint8_t)(uintptr_t)opaque };
    memcpy(packet + 1, data, (size_t)size);
    if (send(m0.queue[1], packet, (size_t)size + 1, MSG_DONTWAIT) != size + 1) {
        atomic_fetch_add(&m0.received_dropped, 1);
    }
}

static bool create_channel(void)
{
    char policy[16], role[16], server[1024] = {0}, stun_server[256] = {0};
    if (read_line("role", role, sizeof(role)) < 0 ||
        read_line("policy", policy, sizeof(policy)) < 0) {
        return false;
    }
    m0.offer = !strcmp(role, "offer");
    const bool relay = !strcmp(policy, "relay");
    const bool direct = !strcmp(policy, "direct");
    if ((!m0.offer && strcmp(role, "answer")) || (!relay && !direct && strcmp(policy, "auto"))) {
        return false;
    }
    const int server_size = read_line("ice-server", server, sizeof(server));
    const bool turn = server_size > 0 && !strncmp(server, "turn:", 5);
    const bool stun = server_size > 0 && !strncmp(server, "stun:", 5);
    if (server_size == -1 || (server_size > 0 && !turn && !stun) ||
        (relay && !turn) || (direct && turn)) {
        return false;
    }
    const int stun_size = read_line("stun-server", stun_server, sizeof(stun_server));
    if (stun_size != -2 && (stun_size < 0 || strncmp(stun_server, "stun:", 5))) {
        return false;
    }
    const char *servers[2];
    int server_count = 0;
    if (server_size > 0) {
        servers[server_count++] = server;
    }
    if (stun_size > 0 && !relay) {
        servers[server_count++] = stun_server;
    }
    const rtcConfiguration config = {
        .iceServers = server_count > 0 ? servers : NULL,
        .iceServersCount = server_count,
        .iceTransportPolicy = relay ? RTC_TRANSPORT_POLICY_RELAY : RTC_TRANSPORT_POLICY_ALL,
        .disableAutoNegotiation = true,
        .maxMessageSize = M0_PAYLOAD,
    };
    m0.peer = rtcCreatePeerConnection(&config);
    if (m0.peer < 0) {
        return false;
    }
    rtcSetUserPointer(m0.peer, (void *)(uintptr_t)m0.generation);
    rtcSetStateChangeCallback(m0.peer, peer_state);
    rtcSetIceStateChangeCallback(m0.peer, ice_state);
    if (rtcSetGatheringStateChangeCallback(m0.peer, gathering) < 0) {
        return false;
    }
    const rtcDataChannelInit channel = {
        .reliability = { .unordered = true, .unreliable = true, .maxRetransmits = 0 },
        .negotiated = true,
        .manualStream = true,
        .stream = 0,
    };
    m0.channel = rtcCreateDataChannelEx(m0.peer, "boxforever-system-link-m0", &channel);
    if (m0.channel < 0) {
        return false;
    }
    rtcSetUserPointer(m0.channel, (void *)(uintptr_t)m0.generation);
    rtcSetOpenCallback(m0.channel, channel_open);
    rtcSetClosedCallback(m0.channel, channel_closed);
    return rtcSetMessageCallback(m0.channel, message) >= 0 &&
           (!m0.offer || rtcSetLocalDescription(m0.peer, "offer") >= 0);
}

static void close_channel(void)
{
    if (m0.channel >= 0) {
        rtcDeleteDataChannel(m0.channel);
        m0.channel = -1;
    }
    if (m0.peer >= 0) {
        rtcDeletePeerConnection(m0.peer);
        m0.peer = -1;
    }
}

static bool start_channel(void)
{
    const char *path = nc_net_config()->online_m0_dir;
    m0.dir = open(path, O_RDONLY | O_DIRECTORY | O_NOFOLLOW | O_CLOEXEC);
    if (m0.dir < 0) {
        return false;
    }
    m0.managed = faccessat(m0.dir, "lease", F_OK, 0) == 0;
    const int marker = openat(m0.dir, "used", O_WRONLY | O_CLOEXEC | O_CREAT | O_EXCL, 0600);
    if (marker < 0) {
        return false;
    }
    close(marker);
    if (socketpair(AF_UNIX, SOCK_DGRAM | SOCK_NONBLOCK | SOCK_CLOEXEC, 0, m0.queue)) {
        return false;
    }
    const int queue_limit = M0_BUFFER_LIMIT;
    if (setsockopt(m0.queue[1], SOL_SOCKET, SO_SNDBUF, &queue_limit, sizeof(queue_limit))) {
        return false;
    }
    m0.generation = 1;
    return create_channel();
}

static bool m0_init(void)
{
    if (start_channel()) {
        nc_log(M0_LOG, "waiting for trusted peer SDP");
        return true;
    }
    close_channel();
    for (unsigned i = 0; i < 2; i++) {
        if (m0.queue[i] >= 0) {
            close(m0.queue[i]);
        }
    }
    if (m0.dir >= 0) {
        close(m0.dir);
    }
    nc_log(M0_LOG, "could not start; check role, policy, ICE configuration and unused session directory");
    return false;
}

static void exchange_sdp(void)
{
    if (m0.peer < 0) {
        return;
    }
    if (!m0.remote_attempted) {
        char sdp[M0_SDP_LIMIT];
        const char *path = m0.generation == 1 ? "remote.sdp" : "remote.retry.sdp";
        const int n = read_file(path, sdp, sizeof(sdp));
        if (n != -2) {
            m0.remote_attempted = true;
            if (n < 0 || rtcSetRemoteDescription(m0.peer, sdp, m0.offer ? "answer" : "offer") < 0 ||
                (!m0.offer && rtcSetLocalDescription(m0.peer, "answer") < 0)) {
                nc_log(M0_LOG, "SDP rejected; start a fresh test session");
            }
        }
    }
    if (!m0.local_written && atomic_load(&m0.gathered_generation) == m0.generation) {
        m0.local_written = true;
        nc_log(M0_LOG, "%s", publish_description() ? "local SDP ready" : "could not write local SDP");
    }
}

static void retry_tick(uint64_t now)
{
    if (m0.generation != 1) {
        return;
    }
    if (!m0.connected) {
        return;
    }
    char approval[8];
    if (read_line("retry.approved", approval, sizeof(approval)) == 1 && approval[0] == '1') {
        close_channel();
        m0.generation++;
        m0.route = M0_IDLE;
        m0.remote_attempted = m0.local_written = false;
        m0.probe_at = 0;
        if (create_channel()) {
            nc_log(M0_LOG, "reconnecting through trusted peer SDP");
        } else {
            close_channel();
            nc_log(M0_LOG, "reconnect initialization failed");
        }
        return;
    }
    if (m0.route) {
        m0.down_since = 0;
        if (m0.retry_requested && !unlinkat(m0.dir, "retry.request", 0)) {
            m0.retry_requested = false;
        }
        return;
    }
    if (!m0.down_since) {
        m0.down_since = now;
    }
    if (!m0.retry_requested && now - m0.down_since >= M0_RETRY_DELAY_MS) {
        const int marker = openat(m0.dir, "retry.request", O_WRONLY | O_CLOEXEC |
                                  O_CREAT | O_EXCL | O_NOFOLLOW, 0600);
        if (marker >= 0) {
            close(marker);
            m0.retry_requested = true;
            nc_log(M0_LOG, "transport lost; waiting for a fresh trusted SDP exchange");
        }
    }
}

static bool send_packet(const uint8_t *packet, size_t length)
{
    const int pending = rtcGetBufferedAmount(m0.channel);
    return rtcIsOpen(m0.channel) && pending >= 0 && (size_t)pending + length <= M0_BUFFER_LIMIT &&
           rtcSendMessage(m0.channel, (const char *)packet, (int)length) >= 0;
}

static void m0_input(const uint8_t *frame, size_t length)
{
    if (length < 14 || length > NC_NET_FRAME_MAX || !m0.route) {
        m0.dropped++;
        return;
    }
    uint8_t packet[M0_PAYLOAD] = { M0_ETHERNET };
    memcpy(packet + 1, frame, length);
    if (send_packet(packet, length + 1)) {
        m0.sent++;
    } else {
        m0.dropped++;
    }
}

static unsigned active_route(void)
{
    char local[512], remote[512];
    if (m0.channel < 0 || !rtcIsOpen(m0.channel) ||
        rtcGetSelectedCandidatePair(m0.peer, local, sizeof(local), remote, sizeof(remote)) <= 0) {
        return M0_IDLE;
    }
    return strstr(local, " typ relay") || strstr(remote, " typ relay") ? M0_RELAY : M0_DIRECT;
}

static void probe_tick(uint64_t now)
{
    if (m0.probe_at && now - m0.probe_at >= 2000) {
        m0.probe_at = 0;
        m0.probe_lost++;
    }
    if (!m0.route || m0.probe_at || now < m0.next_probe) {
        return;
    }
    m0.next_probe = now + 1000;
    m0.sequence++;
    uint8_t ping[M0_PROBE_SIZE] = { M0_PING };
    memcpy(ping + 1, &m0.sequence, sizeof(m0.sequence));
    if (send_packet(ping, sizeof(ping))) {
        m0.probe_count++;
        m0.probe_at = now;
    }
}

static void receive(uint8_t *packet, size_t length, uint64_t now)
{
    if (!m0.route) {
        return;
    }
    if (packet[0] == M0_ETHERNET && length >= 15) {
        const uint8_t *frame = packet + 1;
        uint8_t own[6];
        if (nc_net_mac(own) && !memcmp(frame + 6, own, sizeof(own))) {
            if (!m0.twin) {
                m0.twin = true;
                nc_log(M0_LOG, "duplicate guest MAC; provision separate console identities");
            }
            return;
        }
        nc_net_deliver(frame, length - 1);
        m0.received++;
    } else if (length == M0_PROBE_SIZE && packet[0] == M0_PING) {
        packet[0] = M0_PONG;
        send_packet(packet, length);
    } else if (length == M0_PROBE_SIZE && packet[0] == M0_PONG && m0.probe_at &&
               !memcmp(packet + 1, &m0.sequence, sizeof(m0.sequence))) {
        const unsigned rtt = (unsigned)(now - m0.probe_at);
        if (m0.probe_ok) {
            const unsigned change = rtt > m0.previous_rtt ? rtt - m0.previous_rtt : m0.previous_rtt - rtt;
            m0.jitter += ((double)change - m0.jitter) / 16.0;
        }
        m0.previous_rtt = rtt;
        m0.rtt[m0.probe_ok++ % M0_RTT_SAMPLES] = rtt;
        m0.probe_at = 0;
    }
}

static int by_rtt(const void *lhs, const void *rhs)
{
    const unsigned a = *(const unsigned *)lhs, b = *(const unsigned *)rhs;
    return (a > b) - (a < b);
}

static void summary(void)
{
    unsigned samples[M0_RTT_SAMPLES];
    const size_t count = m0.probe_ok < M0_RTT_SAMPLES ? (size_t)m0.probe_ok : M0_RTT_SAMPLES;
    memcpy(samples, m0.rtt, count * sizeof(*samples));
    qsort(samples, count, sizeof(*samples), by_rtt);
    nc_log(M0_LOG, "frames tx=%llu rx=%llu dropped=%llu/%u; probes sent=%llu lost=%llu samples=%zu",
           (unsigned long long)m0.sent, (unsigned long long)m0.received,
           (unsigned long long)m0.dropped, atomic_load(&m0.received_dropped),
           (unsigned long long)m0.probe_count, (unsigned long long)m0.probe_lost, count);
    if (count) {
        nc_log(M0_LOG, "RTT ms p50=%u p95=%u jitter-ewma=%.1f",
               samples[(count * 50 + 99) / 100 - 1], samples[(count * 95 + 99) / 100 - 1], m0.jitter);
    }
}

static int m0_fill(struct pollfd *fds, int max, int *timeout_ms)
{
    fds[0] = (struct pollfd){ .fd = m0.queue[0], .events = POLLIN };
    *timeout_ms = 250;
    return 1;
}

static bool lease_is_live(void)
{
    char lease[24];
    if (read_line("lease", lease, sizeof(lease)) <= 0 ||
        strspn(lease, "0123456789") != strlen(lease)) {
        return false;
    }
    struct timespec boot_time;
    if (clock_gettime(CLOCK_BOOTTIME, &boot_time) != 0) {
        return false;
    }
    uint64_t now = (uint64_t)boot_time.tv_sec * 1000 + boot_time.tv_nsec / 1000000;
    return strtoull(lease, NULL, 10) > now;
}

static void m0_poll(struct pollfd *fds, int n)
{
    const uint64_t now = now_ms();
    if (now >= m0.next_check) {
        m0.next_check = now + 250;
        if (m0.managed && !m0.revoked && !lease_is_live()) {
            close_channel();
            m0.route = M0_IDLE;
            m0.revoked = true;
            nc_log(M0_LOG, "room lease ended; route=unavailable");
        }
        exchange_sdp();
        const unsigned route = active_route();
        if (route != m0.route) {
            m0.route = route;
            m0.connected |= route != M0_IDLE;
            nc_log(M0_LOG, "route=%s", route == M0_RELAY ? "relay" : route == M0_DIRECT ? "direct" : "unavailable");
        }
        if (!m0.revoked) {
            retry_tick(now);
        }
    }
    if (fds[0].revents & POLLIN) {
        for (unsigned i = 0; i < 128; i++) {
            uint8_t packet[1 + M0_PAYLOAD];
            const ssize_t size = recv(m0.queue[0], packet, sizeof(packet), MSG_TRUNC);
            if (size <= 0) {
                break;
            }
            if (!m0.revoked && size > 1 && size <= (ssize_t)sizeof(packet) && packet[0] == m0.generation) {
                receive(packet + 1, (size_t)size - 1, now);
            }
        }
    }
    probe_tick(now);
    if (now >= m0.next_summary) {
        m0.next_summary = now + 10000;
        summary();
    }
}

const NcNetBackend nc_net_online_m0 = {
    .name = "online-m0",
    .init = m0_init,
    .input = m0_input,
    .fill = m0_fill,
    .poll = m0_poll,
};
