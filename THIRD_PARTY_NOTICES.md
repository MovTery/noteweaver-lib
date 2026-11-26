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
