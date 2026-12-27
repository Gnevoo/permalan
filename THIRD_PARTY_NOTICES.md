# Third-party notices

PermaLAN is licensed under the GNU LGPL, version 3 (see LICENSE and licenses/GPL-3.0.txt). Parts of it follow, or were written from, the work below.

## iroh / iroh-relay — n0, inc.

`src/main/kotlin/dev/permalan/p2p/relay/` is a from-scratch Kotlin client for the iroh relay
protocol (iroh-relay 1.4.1), so that PermaLAN can use relays run for iroh, including n0's public
relays. Its frame layout, handshake, keepalive timings and the idea of preferring a direct path
over the relay follow iroh. Source: https://github.com/n0-computer/iroh (dual-licensed MIT or
Apache-2.0; used here under MIT).

By default PermaLAN connects to n0's public relays (`*.relay.n0.iroh.link`). n0 provides them free
for development and hobby use, rate limited and without an uptime guarantee:
https://docs.iroh.computer/iroh-services/relays/public . They can be replaced with a self-hosted
iroh-relay or a paid relay (see the README).

```
Copyright 2025 N0, INC.

Permission is hereby granted, free of charge, to any
person obtaining a copy of this software and associated
documentation files (the "Software"), to deal in the
Software without restriction, including without
limitation the rights to use, copy, modify, merge,
publish, distribute, sublicense, and/or sell copies of
the Software, and to permit persons to whom the Software
is furnished to do so, subject to the following
conditions:

The above copyright notice and this permission notice
shall be included in all copies or substantial portions
of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF
ANY KIND, EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED
TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A
PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT
SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY
CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION
OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR
IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER
DEALINGS IN THE SOFTWARE.
```

## BLAKE3 — the BLAKE3 authors

`src/main/kotlin/dev/permalan/util/Blake3.kt` is written from the BLAKE3 specification and its
reference implementation, https://github.com/BLAKE3-team/BLAKE3, released into the public domain
under CC0 1.0 (or, at your option, Apache-2.0 or Apache-2.0 with LLVM exceptions).

## P2PC — Tyuanfang

The relay-backed design (start over a relay, move to a direct path when hole punching works, show
direct/relay and latency) was inspired by P2PC, https://github.com/Tyuanfang/P2PClient (MIT). No
P2PC code is included.

## MixinExtras — LlamaLad7

The Forge 1.20.1 jar contains MixinExtras 0.4.1 (`META-INF/jarjar/mixinextras-forge-0.4.1.jar`), unchanged. Fabric and
NeoForge bring it themselves. Source: https://github.com/LlamaLad7/MixinExtras (MIT License, Copyright (c) 2022-present
LlamaLad7).

## PermaLAN up to 1.3.11, and the Forge 1.20.1 port — Gnevoo and Caracol-turbo

PermaLAN was released under the MIT License up to version 1.3.11, and those versions stay under it. The
Forge 1.20.1 port (`src/main/java/dev/permalan/forge/` and related changes) was contributed by Caracol-turbo
under that license, whose notice is kept here:

```
MIT License

Copyright (c) 2026 Gnevoo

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
```
