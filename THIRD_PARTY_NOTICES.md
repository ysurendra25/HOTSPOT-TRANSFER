# Third-party notices

## WebRTC Android SDK

PocketBridge uses the precompiled WebRTC Android library from [webrtc-sdk/android](https://github.com/webrtc-sdk/android), published as `io.github.webrtc-sdk:android`. The library is distributed under the Apache License 2.0. Its upstream source and license are available in that repository.

## AndroidX Core

PocketBridge uses `androidx.core:core` (and the AndroidX libraries it depends on) from the Android Open Source Project for `ServiceCompat` (TransferService's foreground service type). AndroidX is distributed under the Apache License 2.0: https://developer.android.com/jetpack/androidx

## FFmpegKit video library

PocketBridge uses `dev.ffmpegkit-maintained:ffmpeg-kit-video:8.1.7` to prepare a browser-compatible copy when the browser cannot decode the original video. The package is distributed under the GNU Lesser General Public License v3.0 (LGPL-3.0). A copy of the license is in `THIRD_PARTY_LICENSES/FFmpegKit-LGPL-3.0.txt`; the maintained source and build configuration are at [ffmpegkit-maintained/ffmpeg](https://github.com/ffmpegkit-maintained/ffmpeg).

## Windows remote desktop helper

The optional Windows control helper is based on [TaciTech/web-remote-desktop](https://github.com/tacitech/web-remote-desktop), release `v0.1.0`, under the MIT License. PocketBridge adds an offline JPEG stream and browser fallback. The upstream source and MIT license are included under `tools/win-control/upstream-v0.1.0`; the release ZIP includes the complete upstream license as `UPSTREAM-LICENSE.txt`.

## PocketBridge Desktop (Windows app)

PocketBridge Desktop (`tools/desktop`, the desktop mode of the helper above) also includes:

- [jchv/go-webview2](https://github.com/jchv/go-webview2) (MIT) for the WebView2 window, and
  [jchv/go-winloader](https://github.com/jchv/go-winloader) (ISC), which it uses.
- `WebView2Loader.dll` from the Microsoft Edge WebView2 SDK, shipped next to the exe, under
  Microsoft's BSD-style license reproduced below.
- [fyne-io/systray](https://github.com/fyne-io/systray) (Apache License 2.0) for the tray icon.
- [skip2/go-qrcode](https://github.com/skip2/go-qrcode) (MIT) and
  [golang.org/x/sys](https://pkg.go.dev/golang.org/x/sys) (BSD-3-Clause), already used by the helper.
- The installers are built with [NSIS](https://nsis.sourceforge.io/) 3.11; its installer stub is
  under the zlib/libpng license.

The installer, tray, single instance, autostart and app identity took ideas (no code) from
[TwinDesk](https://github.com/InukaAsith/TwinDesk), which is GPL-3.0. PocketBridge is Apache-2.0,
which cannot take in GPL-3.0 code, so nothing from TwinDesk was copied; everything in
`tools/desktop` and `desktop*.go` was written for PocketBridge.

License texts are also in `THIRD_PARTY_LICENSES/`.

### go-webview2 (MIT)

    MIT License

    Copyright (c) 2020 John Chadwick
    Some portions Copyright (c) 2017 Serge Zaitsev

    Permission is hereby granted, free of charge, to any person obtaining a copy
    of this software and associated documentation files (the "Software"), to deal
    in the Software without restriction, including without limitation the rights
    to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
    copies of the Software, and to permit persons to whom the Software is
    furnished to do so, subject to the following conditions:

    The above copyright notice and this permission notice shall be included in all
    copies or substantial portions of the Software.

    THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
    IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
    FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
    AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
    LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
    OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
    SOFTWARE.

### go-winloader (ISC)

    # ISC License

    Copyright © 2021, John Chadwick <john@jchw.io>

    Permission to use, copy, modify, and/or distribute this software for any purpose with or without fee is hereby granted, provided that the above copyright notice and this permission notice appear in all copies.

    THE SOFTWARE IS PROVIDED "AS IS" AND THE AUTHOR DISCLAIMS ALL WARRANTIES WITH REGARD TO THIS SOFTWARE INCLUDING ALL IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS. IN NO EVENT SHALL THE AUTHOR BE LIABLE FOR ANY SPECIAL, DIRECT, INDIRECT, OR CONSEQUENTIAL DAMAGES OR ANY DAMAGES WHATSOEVER RESULTING FROM LOSS OF USE, DATA OR PROFITS, WHETHER IN AN ACTION OF CONTRACT, NEGLIGENCE OR OTHER TORTIOUS ACTION, ARISING OUT OF OR IN CONNECTION WITH THE USE OR PERFORMANCE OF THIS SOFTWARE.

### WebView2Loader.dll (Microsoft Edge WebView2 SDK)

    Copyright (C) Microsoft Corporation. All rights reserved.

    Redistribution and use in source and binary forms, with or without
    modification, are permitted provided that the following conditions are
    met:

       * Redistributions of source code must retain the above copyright
    notice, this list of conditions and the following disclaimer.
       * Redistributions in binary form must reproduce the above
    copyright notice, this list of conditions and the following disclaimer
    in the documentation and/or other materials provided with the
    distribution.
       * The name of Microsoft Corporation, or the names of its contributors 
    may not be used to endorse or promote products derived from this
    software without specific prior written permission.

    THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS
    "AS IS" AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT
    LIMITED TO, THE IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR
    A PARTICULAR PURPOSE ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT
    OWNER OR CONTRIBUTORS BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL,
    SPECIAL, EXEMPLARY, OR CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT
    LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES; LOSS OF USE,
    DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON ANY
    THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT
    (INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE
    OF THIS SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
