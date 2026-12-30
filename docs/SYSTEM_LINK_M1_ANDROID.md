# Android QA for BoxForever Online M1

The private room action is available on the supported Halo 2 card and in the library menu when a room origin is configured. The card creates the room, Android shares its invitation and the guest confirms entry from the invitation or code. Both players explicitly open the game. The last step remains inside Halo 2 System Link.

The app validates the selected local image by reading its default XBE. It checks revision and hash, the title-update path and the enabled game mods or cheats. Repeat validation is done before the native launch. An invitation can be previewed while another game is open. Joining or opening the room's game waits for the current game to be closed by the user.

`RoomControlService` is bound by the library and by each online native run. It is the only Android component that renews room membership. Dismissing the room dialog retains membership. A chip in the library reopens the existing room, including after a process restart if the server still recognizes the same player and membership. Use **Leave room** to leave deliberately.

The service also exchanges complete SDP for each native run. That process reads its ephemeral launch files and runs libdatachannel with STUN and coturn in AUTO. During a control outage the app displays that it is reconnecting to the room service. The native channel can continue until its last confirmed monotonic lease deadline. The room interface explains when access ends and offers the normal invitation and code flow. The bridge supports one in-place transport retry. Closing a game releases its signaling files, while the room can remain accessible from the library. Halo 2 itself determines whether an existing match survived a transport interruption.

## QA build

- Build the native M0 backend as described in [the native build instructions](SYSTEM_LINK_M0.md), using this worktree. Stage the resulting `libhakuxcore.so` and `libdatachannel.so` in the same JNI directory as the other app libraries.
- Use `-PhakuxApplicationId=io.github.wannamingo.boxforever.onlinem1 -PboxForeverOnlineOrigin=http://127.0.0.1:8787` with `:app:assembleDebug` for the isolated loopback QA build. The M0 ADB stage flag is not needed. An unspecified origin disables the M1 entry points.
- Start the [room API](../online/rooms/README.md) with a real coturn endpoint. Forward each device's loopback port using `adb -s SERIAL reverse tcp:8787 tcp:8787`. The QA invite page has a button to open the invite in Android. USB carries HTTP control traffic only. Compare the selected routes and play a real game with the consoles on different networks.
## HTTPS App Links gate

Use the isolated package `io.github.wannamingo.boxforever.onlinem1https` and set `-PboxForeverOnlineOrigin=https://<qa-host>` for `:app:assembleDebug`. Verify the signed APK with `apksigner verify --print-certs`. Pass its actual Android package (including `.debug`) and signing certificate SHA-256 to the room service using `--android-package` and `--android-cert-sha256`. Use the same HTTPS origin on the service and the APK. The association must be available as `https://<qa-host>/.well-known/assetlinks.json` with a successful JSON response and no redirect. Route that path, `/online/invite/*` and `/v1/*` through the HTTPS reverse proxy. [Android App Links association](https://developer.android.com/training/app-links/configure-assetlinks)

With the guest's fresh QA package absent, open the invitation normally from another app and verify the browser fallback can install BoxForever or show the manual code. Install the matching signed QA APK. Add the supported Halo 2 image through the library. Then force Android domain verification and check the state of the intended hostname.

```sh
adb shell pm verify-app-links --re-verify io.github.wannamingo.boxforever.onlinem1https.debug
adb shell pm get-app-links io.github.wannamingo.boxforever.onlinem1https.debug
```

Allow time for the platform verifier to finish. Confirm the test host is `verified`, then open the original invite from another app or through a plain `ACTION_VIEW` with no package or component override. The system should open the invitation dialog directly and one confirmation should put the guest in the same room. Repeat after rotating the guest display while the invite is pending. The off-host and non-invitation URLs should remain with the browser. Do not copy tokens or invitation URLs into reports. [Android device verification procedure](https://developer.android.com/training/app-links/verify-applinks)

The earlier loopback APK remains available for transport tests. The HTTPS build can exercise invitation routing and room admission independently of a TURN allocation or match.

## Room voice QA

Add `-PboxForeverOnlineVoice=true` together with the configured room origin. Start a room service with optional LiveKit credentials as described in the [room service README](../online/rooms/README.md#голос-закрытой-комнаты). The public BoxForever 3.2.6 APK enables this feature. Builds configured without room voice omit the voice SDK and microphone permission. BoxForever routes microphone audio to the room through LiveKit at the Android app level. Games running in the emulator do not receive that audio as Xbox Communicator input.

With two devices in the same Halo 2 room, verify both can listen before either requests access to the microphone. Deny the first permission request, then grant it and check explicit mute and push-to-talk. Verify the other device can hear the speaker. Open the voice panel over the running game. Hold an unbound Guide/Mode button to open or close it without pausing, then use D-pad and A to start and release PTT. A short Guide press retains the pause menu. Verify that returning to the library keeps room membership, and that leaving the room or losing the membership lease ends voice. The voice check is independent of the Halo 2 System Link match test.
