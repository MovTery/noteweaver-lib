# Third-Party Notices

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
