# Third-Party Notices

This file lists the runtime dependencies of NoteWeaver, matching the "引用开源项目" table in `README.md`.

## kotlinx-coroutines

`core` and downstream modules use coroutines for loading, scanning and playback coordination:

- Maven coordinate: `org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0` (`kotlinx-coroutines-android` in `platform-android`)
- Copyright © JetBrains s.r.o.
- License: [Apache License 2.0](https://www.apache.org/licenses/LICENSE-2.0)
- Upstream project: [Kotlin/kotlinx.coroutines](https://github.com/Kotlin/kotlinx.coroutines)

## kotlinx-serialization-json

`provider-minecraft` uses kotlinx.serialization to parse asset index and `sounds.json` data:

- Maven coordinate: `org.jetbrains.kotlinx:kotlinx-serialization-json:1.7.3`
- Copyright © JetBrains s.r.o.
- License: [Apache License 2.0](https://www.apache.org/licenses/LICENSE-2.0)
- Upstream project: [Kotlin/kotlinx.serialization](https://github.com/Kotlin/kotlinx.serialization)

## Okio

`core` uses okio `Path`/`FileSystem` as the file layer shared across JVM and Native targets:

- Maven coordinate: `com.squareup.okio:okio:3.9.0`
- Copyright © Square, Inc.
- License: [Apache License 2.0](https://www.apache.org/licenses/LICENSE-2.0)
- Upstream project: [square/okio](https://square.github.io/okio/)

## J-Ogg / Vorbis

`platform-windows` uses the following runtime dependency to decode OGG/Vorbis instrument samples:

- Maven coordinate: `com.github.stephengold:j-ogg-vorbis:1.0.6`
- Upstream project: [J-Ogg](http://www.j-ogg.de)
- Maintained source distribution: [stephengold/j-ogg-all](https://github.com/stephengold/j-ogg-all)
- License: the permissive [J-Ogg license](https://github.com/stephengold/j-ogg-all/blob/master/LICENSE), which allows use, modification, redistribution and inclusion in free or commercial software, subject to the attribution below.

The following attribution is retained as required by J-Ogg:

> This software is based on or using the J-Ogg library available from http://www.j-ogg.de and copyrighted by Tor-Einar Jarnbjo.

No J-Ogg source code is vendored in this repository. The dependency is resolved by Gradle when building `platform-windows`.

## stb_vorbis

The `mingwX64` target of `platform-windows` uses stb_vorbis to decode OGG/Vorbis instrument samples:

- Version: 1.25
- Upstream project: [nothings/stb](https://github.com/nothings/stb)
- Vendored source: `platform-windows/src/nativeVendor/stb_vorbis.c`
- Original author: Sean Barrett and the contributors listed in the source file
- License: dual-licensed under the MIT License or public domain (Unlicense); both complete license texts are retained at the end of the vendored source file

The Gradle build extracts the declaration header from this file and compiles it into a static library with MinGW GCC. The JVM target does not use stb_vorbis and continues to use J-Ogg.
