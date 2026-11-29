# HControl

A small personal Android app to see and control devices on a home router
(EARTH-4222 / Realtek "boa" web UI at 192.168.1.1) while the phone is on home Wi-Fi.

- Device list: online now, seen recently, and history kept on the phone, with editable names
- Disconnect & block a device from Wi-Fi (router's Wi-Fi access-control deny list, both bands)
- Internet time limits per device (router's Parental Control, by MAC)
- Speed limit per device (router's QoS traffic shaping, by current IP)

You log in with the router's own login page inside the app; the app then drives the
router's own pages in the background.

## Install

Download `HControl.apk` from the latest release on the phone and open it
(allow "install unknown apps" for your browser when asked).

Builds run automatically on GitHub Actions on every push to `main`.
