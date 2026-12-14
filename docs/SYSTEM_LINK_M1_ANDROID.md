# Android QA for BoxForever Online M1

The private room action is available on the supported Halo 2 card and in the library menu when a room origin is configured. The card creates the room, Android shares its invitation and the guest confirms entry from the invitation or code. Both players explicitly open the game. The last step remains inside Halo 2 System Link.

The app validates the selected local image by reading its default XBE. It checks revision and hash, the title-update path and the enabled game mods or cheats. Repeat validation is done before the native launch. An invitation can be previewed while another game is open. Joining or opening the room's game waits for the current game to be closed by the user.

`RoomControlService` runs in Android's main app process while the native activity is bound. It renews room membership and exchanges complete SDP through the room API. The native process reads its ephemeral launch files and runs libdatachannel with STUN and coturn, both in AUTO. Native closes the data channel if the room lease expires. The bridge supports one in-place transport retry. It cannot guarantee that Halo 2 preserves an existing match after a transport interruption.

## QA build

- Build the native M0 backend as described in [the native build instructions](SYSTEM_LINK_M0.md), using this worktree. Stage the resulting `libhakuxcore.so` and `libdatachannel.so` in the same JNI directory as the other app libraries.
- Use `-PhakuxApplicationId=io.github.wannamingo.boxforever.onlinem1 -PboxForeverOnlineOrigin=http://127.0.0.1:8787` with `:app:assembleDebug` for the isolated loopback QA build. The M0 ADB stage flag is not needed. An unspecified origin disables the M1 entry points.
- Start the [room API](../online/rooms/README.md) with a real coturn endpoint. Forward each device's loopback port using `adb -s SERIAL reverse tcp:8787 tcp:8787`. The QA invite page has a button to open the invite in Android. USB carries HTTP control traffic only. Compare the selected routes and play a real game with the consoles on different networks.
- For a configured HTTPS origin Android uses the `/online/invite/` App Link filter. A host dedicated to the approved package and signing certificate must publish its Digital Asset Links association before the operating system can verify that path. [Android App Links verification](https://developer.android.com/training/app-links/verify-applinks)

The signed QA APK uses a loopback control origin. An externally verified HTTPS App Link needs its own host configuration and hardware test.
