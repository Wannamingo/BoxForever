# LAN discovery regression

The test exercises the real `native/net/lan.c` backend with deterministic
send/receive and time. No Wi-Fi traffic is sent. Its socket binds an ephemeral
port. A single remote hello reaches the backend; later broadcast traffic may
be lost, so a discovery frame must also be copied intact to the learned local
endpoint. It also checks periodic advertisement without configured peers,
hello suppression from the guest, no hello reply loop, ordinary unicast,
named-peer duplicate suppression, and expiry of learned endpoints.

Build using CMake on POSIX or with the Android NDK toolchain, then run
`test_lan_discovery` (on Android, push it to `/data/local/tmp`). No game,
saves, or app settings are used. The CMake option `LAN_SOURCE` can point at an
absolute path to an earlier `lan.c` for a negative control. The original
3.2.3 backend must fail the first automatic-advertisement check; the candidate
must pass the complete scenario.
