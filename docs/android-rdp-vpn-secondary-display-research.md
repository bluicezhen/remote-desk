# Android VPN + Windows RDP + secondary-display touchpad architecture

## Scope and executive recommendation

Build this as three separable layers:

1. **Transport/VPN**: an Android `VpnService` establishes a tunnel to the Windows network (WireGuard or an existing enterprise VPN). Keep this separate from the RDP connection. If the VPN is only needed to reach a private RDP endpoint, prefer split tunneling and route only the Windows subnet.
2. **RDP engine**: use an upstream protocol implementation, preferably FreeRDP (`libfreerdp`/`libfreerdp-client`) through a small JNI facade. Decode into an Android `Surface` and send pointer, button, wheel, keyboard and touch events from the phone UI as RDP input PDUs.
3. **Presentation/UI**: enumerate displays with `DisplayManager`; launch a dedicated remote-desktop Activity on the external display (or use `Presentation`), while the phone Activity remains a touchpad/control surface. The touchpad must send events to the RDP session; it should not attempt to inject Android system events into the external display.

This is feasible for an app-owned RDP client. A normal third-party Android app cannot reliably move the Android system cursor or inject arbitrary input into another app/window on a physical display. The remote Windows session is the correct input target.

## Primary sources and implications

- Android multi-display guidance: [multi-display](https://developer.android.com/develop/ui/views/layout/multi-window/multi-display), [`Presentation`](https://developer.android.com/reference/android/app/Presentation), [`ActivityOptions.setLaunchDisplayId`](https://developer.android.com/reference/android/app/ActivityOptions#setLaunchDisplayId(int)), and [`DisplayManager`](https://developer.android.com/reference/android/hardware/display/DisplayManager). These APIs provide display selection and display-scoped resources; they do not grant cross-app input injection.
- Android input routing: [AOSP multi-display input routing](https://source.android.com/docs/core/display/multi_display/input-routing). Treat physical-display/system input as platform-managed. `InputManager.injectInputEvent`/`INJECT_EVENTS` are protected (`signature|privileged`); reflection is not a supported product path. Accessibility `dispatchGesture` requires explicit user enablement and is gesture semantics, not a general relative mouse driver.
- VPN API: [`VpnService`](https://developer.android.com/reference/android/net/VpnService). The app creates a TUN interface using `VpnService.Builder.establish()`, and Android requires user approval for the VPN. Call `VpnService.protect()` on the tunnel's underlying socket so the tunnel does not route into itself. A foreground service and persistent notification are expected for a long-lived connection; handle `onRevoke()`, process death, network changes, and MTU/IPv4/IPv6/DNS policy.
- Microsoft protocol specification: [MS-RDPBCGR](https://learn.microsoft.com/en-us/openspecs/windows_protocols/ms-rdpbcgr/). Microsoft describes RDP as transferring graphics from the remote computer and transporting user input for local injection. The specification is usable for interoperability, but its intellectual-property notice says documentation permission is not a patent license; review the Open Specifications Promise/patent map and obtain legal advice before shipping a commercial implementation.
- FreeRDP upstream: [repository](https://github.com/FreeRDP/FreeRDP), [license](https://github.com/FreeRDP/FreeRDP/blob/master/LICENSE), [Android client documentation/source](https://github.com/FreeRDP/FreeRDP/tree/master/client/Android). FreeRDP is a practical upstream base and has Android client code, but audit the exact revision and all bundled/linked components. Preserve notices and provide source/offer obligations required by its Apache-2.0 license and any component-specific licenses; do not assume the whole dependency graph has one license.
- WireGuard upstream: [wireguard.com](https://www.wireguard.com/), [Android source](https://git.zx2c4.com/wireguard-android/). WireGuard Android is GPL-2.0; the userspace/kernel components and any embedding route must be reviewed separately. Do not copy the Android app wholesale into a proprietary app without a GPL compliance strategy. For a proprietary product, evaluate a separately licensed commercial SDK or run the VPN as a managed external profile instead.
- OpenVPN 3: [upstream repository](https://github.com/OpenVPN/openvpn3). OpenVPN 3 core is AGPL-3.0; commercial/closed distribution requires a deliberate licensing decision or commercial license. StrongSwan Android is another established option but is GPL-2.0 ([upstream](https://github.com/strongswan/strongswan)).

## Detailed data flow

`Touchpad Activity` -> normalized pointer state (relative deltas, absolute coordinates, button transitions, wheel, key state) -> RDP session input API -> Windows RDP server.

`RDP graphics channel` -> FreeRDP decoder -> native/Android pixel surface -> external-display Activity/Presentation.

`VpnService TUN` -> VPN engine packet I/O -> protected tunnel socket -> Windows VPN gateway/router. The RDP TCP/UDP connection then uses normal Android sockets and is routed through the VPN according to routes. Avoid implementing an RDP-over-TUN protocol unless the product specifically needs a custom gateway.

Use a shared session/controller repository rather than passing bitmaps/events through Activities. The phone Activity owns gesture interpretation; the external-display Activity owns rendering and display lifecycle. On display removal, stop rendering and keep or explicitly terminate the RDP session according to UX policy.

## SDK/dependency choices

### RDP

- **Preferred first prototype: FreeRDP via CMake + NDK + JNI.** A native bridge should expose connect/disconnect, resize/reconnect, frame callbacks or a `Surface`, and input methods. Pin a commit/tag, build only required codecs/channels, and test x86_64/arm64-v8a. FreeRDP's Android client may be a reference but is not necessarily a drop-in modern Android library.
- **Alternative: implement against a maintained commercial RDP SDK** if support, codec coverage, NLA/CredSSP behavior, and patent/licensing risk are more important than source availability. Obtain written redistribution terms.
- **Avoid writing a new RDP stack** for an MVP: protocol breadth includes TLS/CredSSP/NLA, graphics codecs, dynamic resolution, clipboard, audio, smart cards, device redirection and UDP transports.

### VPN

- **Preferred product shape:** use a separately managed WireGuard/OpenVPN profile if enterprise deployment permits; the app only consumes the resulting network. This avoids embedding copyleft code.
- **Embedded:** implement `VpnService` and integrate an upstream engine only after licensing review. WireGuard's Android app and OpenVPN3/strongSwan are not automatically permissive SDKs. A custom minimal tunnel is high risk unless the protocol and server are controlled by the product.
- Use AndroidX lifecycle/core and Kotlin coroutines for service/session state, but keep the packet path off the main thread. Native crypto should come from audited upstream libraries/OS primitives, not ad-hoc Java/Kotlin crypto.

### Display/UI

- Kotlin + AndroidX; `DisplayManager.DisplayListener` for hot-plug.
- Dedicated external-display Activity is generally easier to reason about than a long-lived `Presentation`; use display-specific `Context`/resources and handle density, rotation, insets and configuration changes.
- `SurfaceView`/`TextureView` is appropriate for native RDP frames. Compose can host the phone touchpad UI, but native surface integration and frame pacing should be measured before committing to a Compose-only renderer.

## Build integration

- Use Gradle version catalogs and pin all artifacts; pin the FreeRDP source commit and record its submodules/licenses in a NOTICE/SBOM file.
- Android module: `externalNativeBuild.cmake`, NDK ABI filters (`arm64-v8a`, optionally `x86_64`), JNI bridge, and a reproducible native dependency build. Do not download arbitrary native binaries at build time.
- Add explicit packaging rules for native `.so` files and license/NOTICE assets. Run `./gradlew lint test connectedCheck` plus native unit tests and protocol interop tests against Windows versions actually supported.
- VPN service declaration must include `android.permission.BIND_VPN_SERVICE` and the `android.net.VpnService` intent filter. Long-lived VPN/RDP sessions need foreground-service policy review, notification channels, battery/network restrictions, and current Android target-SDK behavior.
- Keep RDP and VPN credentials out of logs and APK resources. Use Android Keystore-backed encrypted storage; prefer certificate/credential authentication where the server supports it, and require user confirmation before connecting to a new host.

## Security checklist

- RDP: require TLS/NLA; reject or clearly warn on certificate mismatch; validate host identity; disable legacy insecure security layers; make clipboard, drive, audio, printer and device redirection opt-in and least-privilege.
- VPN: route narrowly (split tunnel), protect the tunnel socket, prevent DNS leaks if full tunnel is selected, verify server public key/certificate, and fail closed on tunnel teardown when the user expects a kill switch. Do not claim VPN privacy merely because a TUN interface exists.
- Input: treat the touchpad as a privileged remote-control surface. Add lock/hold-to-connect, visible session status, an emergency disconnect, and protection against accidental taps. Avoid accessibility permission unless the product truly needs Android-side automation.
- Native memory safety: isolate/update FreeRDP promptly, fuzz malformed server data where possible, minimize channels/codecs, and consider a native crash containment/reconnect strategy.
- Windows: RDP exposure should be behind VPN/firewall, with Network Level Authentication, strong credentials/MFA where supported, account lockout and event logging. Never tell users to expose TCP 3389 directly to the Internet.

## Licensing/legal caveats

1. FreeRDP's repository license is not the same thing as a clean license for every transitive codec/crypto component; generate a dependency/license inventory for the exact build.
2. WireGuard Android, OpenVPN3, and strongSwan have copyleft licensing considerations. Embedding, modifying, or statically linking can trigger source-distribution and notice obligations; obtain counsel or a commercial license for closed-source distribution.
3. Microsoft's RDP Open Specifications are documentation, not a blanket patent/trademark license. Check the current patent map/Open Specifications Promise and Windows Server/client access licensing for the deployment model.
4. Do not use Microsoft Remote Desktop branding, icons, or claims of affiliation without permission. Respect Android and Google Play policies for VPN and foreground services, including prominent disclosure and user control.

## MVP sequence

1. Connect to a lab Windows host over local Wi-Fi using FreeRDP; render on the phone first and send touchpad events.
2. Add external-display Activity and verify hot-plug, density/rotation, reconnect and frame pacing.
3. Add a mock `VpnService`/test tunnel, then integrate the chosen VPN engine and verify split routes/DNS and socket protection.
4. Add NLA/TLS certificate UX, redirection controls, credential storage, crash/fuzz testing, SBOM/NOTICE generation and Windows-version compatibility tests.
