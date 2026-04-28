# GridFox

`GridFox` is a separate Android-first FT8 project that lives next to `Hamdroid`, but not inside the same repository.

## Product idea

`GridFox` is intended to become a mobile FT8 client for Android with:

* band selection
* FT8 waterfall and activity view
* live decode list
* station map
* received message journal
* WebSDR source support
* later RTL-SDR source support

## Product role

Unlike `Hamdroid`, which is focused on general SDR listening and decoder tools, `GridFox` is a dedicated FT8 application with its own workflow and UI.

## Current status

This project now contains a working Android application prototype with:

* FT8 native decoding
* public KiwiSDR live sources
* sample replay
* map and journal UI
* first-pass RTL-SDR USB support on Android

## Repository scope

This repository intentionally contains only the code and vendor sources required to build the current application:

* the Android app itself
* a trimmed vendored copy of `ft8_lib` for native FT8 decoding
* the vendored `RTL-SDR` Android driver stack used by the USB receiver path

## RTL-SDR notes

The current `RTL-SDR` integration is built on the vendored Android driver stack in [vendor/rtl_tcp_andro_ref](vendor/rtl_tcp_andro_ref), which includes:

* `signalwareltd/rtl_tcp_andro-`
* `osmocom/rtl-sdr`
* `libusb`

Please review the upstream license files in that vendor tree before redistributing builds that include the RTL-SDR path.

The native FT8 decoder is based on a trimmed vendored copy of `ft8_lib` in [vendor/ft8_lib](vendor/ft8_lib).

See [TECHSPEC.MD](TECHSPEC.MD).
