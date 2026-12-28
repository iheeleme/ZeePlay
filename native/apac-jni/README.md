# apac-jni (experimental, Zeekr)

JNI bridge from `com.shilapi.xcertplay.media.ApacDecoder` to `apac-core` (0.4.0 with layouts by declared family, from the
[nobleKr fork](https://github.com/nobleKr/MacinDecode-APAC-Core/tree/feat-512-layout), pinned to a commit), the decoding core of
[mapac](https://github.com/SakuzyPeng/MacinDecode-APAC-Core), an independent APAC (Apple Positional Audio Codec)
decoder. Built only with `-Papac=true`:

Needs Rust 1.86+ and cargo-ndk 4.0.3+; the full setup is in
[docs/ZEEKR-BUILD.md](../../docs/ZEEKR-BUILD.md#spatial-audio-decoder-optional).

```
rustup target add aarch64-linux-android
cargo install cargo-ndk --locked
./gradlew -Pdiplay.edition=zeekr -Papac=true :mobile:assembleRelease
```

Third-party code (fetched by Cargo, not vendored here):

- `apac-core` — MIT AND Apache-2.0. Its AAC Huffman codebooks, band offsets and TNS limits come from vo-aacenc
  (Copyright 2003-2010 VisualOn, Inc., Apache License 2.0). The project states it contains no Apple binaries,
  decompiled code or SDK files; its format constants were measured through the public AudioConverter API.
  APAC may be covered by third-party patents; its licence grants no patent rights.
- `jni` — MIT OR Apache-2.0.

The full licence texts of every crate in `Cargo.lock` ship with the crates; see `cargo about` or the crates'
sources to list them for a release.
