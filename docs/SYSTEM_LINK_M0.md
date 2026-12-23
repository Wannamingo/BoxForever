# BoxForever Online M0

The M0 build runs one two-device game over a WebRTC data channel. It carries the guest's Ethernet frames through the existing native NIC queues. The regular LAN backend is the control for the same game and remains available whenever a QA session is inactive.

## Test build

- Start from BoxForever 3.2.3 and use the Android toolchain in [android/README.md](../android/README.md).
- Use [libdatachannel v0.25.0](https://github.com/paullouisageneau/libdatachannel/releases/tag/v0.25.0), commit `af4d275e6a61ba3da7ed83dec8d2edb63f51a2bc`, with its pinned submodules. Build and install [Mbed TLS 3.6.5](https://github.com/Mbed-TLS/mbedtls/releases/tag/mbedtls-3.6.5) for the same Android ABI and API, with position-independent static libraries and programs/tests disabled. Enable `MBEDTLS_SSL_DTLS_SRTP` in the Mbed TLS build configuration, as required by the DTLS implementation in this libdatachannel version.
- Add `-DHAKUX_ONLINE_M0=<libdatachannel-source>` and `-DMbedTLS_DIR=<android-install>/lib/cmake/MbedTLS` to the native CMake command and build the app libraries. Copy `datachannel-m0/libdatachannel.so` to the QA worktree's `android/app/src/main/jniLibs/arm64-v8a` alongside the new core. Build `:app:assembleDebug` with `-PhakuxApplicationId=io.github.wannamingo.boxforever.onlinem0 -PboxForeverOnlineM0=true`. These settings are only for `io.github.wannamingo.boxforever.onlinem0.debug`.

## Match

1. Use the same Halo 2 USA/Europe build on both devices, Title ID `4D530064`, XBE certificate version `3`. Use a fresh guest HDD per device. Disable mods and start from the disc without a state restore. Record the runtime TU and image hashes.
2. With the stock 3.2.3 core in the QA package, select LAN on both devices on the same Wi-Fi. Play to the results screen on both. Repeat with the other device hosting. Record the map, mode, score, elapsed time and both players' movement.
3. Exit the games normally and install the M0 candidate over that QA package. Stage a fresh transport session. Start Halo 2 on both devices and exchange the private SDP files while the games are running.

```text
python tools/native/online-m0.py DEVICE_A DEVICE_B stage --policy direct
python tools/native/online-m0.py DEVICE_A DEVICE_B exchange SESSION_ID
```

`direct` uses local ICE candidates and optionally a STUN URI loaded with `--ice-server-file`. To test the relay, use a test TURN server with short-lived credentials and pass a private file containing its libdatachannel ICE URI (`turn:USER:PASSWORD@HOST:PORT`), then stage with `--policy relay`. Use `--policy auto` with the test TURN URI for fallback testing. Keep credentials and SDP out of transcripts and committed files. Exchange SDP through the ADB helper, which transfers both descriptions directly between the isolated app data directories.

4. On both devices confirm `route=direct` or `route=relay` in the `hakuX-online-m0` log. Record probe sample count, losses, RTT p50/p95, jitter and queue drops. The route and probes show transport status. Start the match from the game's System Link menu, observe the other player in-game and play to both results screens.
5. Before testing a route interruption, start `python tools/native/online-m0.py DEVICE_A DEVICE_B recover SESSION_ID` on the ADB host. It waits for a retry request from the original activated peers. After an established route has been unavailable for five seconds, the native test backend requests one retry. The ADB controller waits another twelve seconds for spontaneous recovery, then exchanges a fresh SDP pair for the same session if the request remains. A new generation replaces the failed channel while the emulator process stays active. Short interruptions that keep the channel usable need no SDP exchange. Record whether the channel returns and whether the same match survives, then confirm gameplay in a new match if the original guest session ended. This procedure uses a continuously connected ADB controller. Membership recovery and retry across an Android process restart require a control service.
6. After leaving the games, run `python tools/native/online-m0.py DEVICE_A DEVICE_B disarm SESSION_ID` to remove that session's selector, ICE configuration and SDP. Start subsequent matches in the same game session or stage a fresh directory after a cold launch.

The transport supports one authorized SDP counterpart. Game data uses unordered delivery with zero retransmissions. Measurements on one Wi-Fi are a transport smoke check. For M0 acceptance, repeat from distinct networks, including forced TURN and automatic fallback, and record the results against the product test matrix.

## Independent control path and room isolation

Use the `control` action in place of `exchange` after both devices start the same staged session. Give it a new marker path, then create the marker once both devices are playing. The controller closes and reopens its loopback listener for five seconds by default. It checks that both original members return once each and keeps the original SDP. Record the match before, during and after the interruption, including the native PIDs, counters and final scores. A short control interruption leaves the ICE/DTLS game channel active.

```text
python tools/native/online-m0.py DEVICE_A DEVICE_B control SESSION_ID --cut-when PATH_TO_NEW_MARKER
```

The host-side fixture grants two preassigned participants access to their own room and keeps membership in memory while its listener is closed. ADB carries the selected SDP to the two QA app processes. This fixture is local to the test PC and can be used without rebuilding r3. If the planned fault is in the game transport, use `recover` instead.

For a direct channel established from `--policy auto` with a staged TURN URI, `recover --relay-on-retry` makes the ADB controller use the existing TURN configuration after a persistent loss. Both policies are set before either peer creates the replacement channel. This checks a direct-to-relay reconnect, while a test of natural fallback at initial connection still uses unrestricted AUTO signaling in a network pair that prevents direct connection.

Run the host tests from `tools/native` with `python -B -m unittest -v test_online_m0_room`. To verify both the signaling and game data boundaries, build the existing `online_m0_smoke` CMake target and run `python tools/native/online_m0_room_smoke.py DEVICE PATH_TO_BINARY`. It starts four temporary native processes on one Android device, exchanges SDP in two rooms, and verifies that the two pairs keep receiving frames only from their assigned partner during the independent control outage. This is a transport test and uses no Xbox title.

For a separate headless recovery test, add `--turn-recovery` to the same executable runner and pass the temporary TURN URI on stdin. The fixture starts two peers, verifies a direct route and pauses one test process for 30 seconds. Once the remaining peer requests recovery, it resumes the paused process, stages TURN for both peers and exchanges replacement descriptions. The test only passes when traffic resumes through relay in the original processes. This tests an induced outage on one device. The independent real-network AUTO run still has its own acceptance criterion.

Run `online_m0_auto_smoke.sh` in Android shell with the path to the freshly built `online_m0_smoke` executable to test initial AUTO selection with complete SDP. It compares an unrestricted direct run, a negative control with peer UDP blocked and no TURN configured, and the same packet restriction with a loopback TURN server. In the first and third runs both peers must advertise host and relay candidates. Both peers must deliver 60- and 1536-byte guest frames, and the restricted TURN run must select relay without first connecting directly. The socket restriction is linked into the test executable only. This simulates a restrictive network without changing Android Wi-Fi, routing or firewall settings. It complements testing with a naturally restrictive internet connection.

When investigating a drop, keep each device's `transport gen=` transitions alongside the existing `route=`, frame and probe summaries. The ICE, peer and data channel notifications identify the layer that reports a state change and the SDP generation it applies to. Correlate clocks separately before comparing with device network events or the relay server. These transitions contain state labels only and omit SDP, addresses and server credentials.
