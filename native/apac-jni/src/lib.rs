//! JNI bridge for `com.shilapi.xcertplay.media.ApacDecoder`: one APAC decoder per handle, built from the stream's
//! magic cookie, decoding one packet (1024 frames) at a time into interleaved Float32 in the stream's own channel
//! order. Handles index a registry, so no raw pointers cross the boundary.

use std::collections::HashMap;
use std::sync::atomic::{AtomicI64, Ordering};
use std::sync::Mutex;

use apac_core::{Config, Decoder};
use jni::objects::{JByteArray, JClass, JFloatArray};
use jni::sys::{jint, jlong};
use jni::JNIEnv;

static NEXT: AtomicI64 = AtomicI64::new(1);
static DECODERS: Mutex<Option<HashMap<i64, Decoder>>> = Mutex::new(None);

/// Errors returned to Kotlin as negative frame counts.
const ERR_NO_DECODER: jint = -1;
const ERR_DECODE: jint = -2;
const ERR_BUFFER: jint = -3;
const ERR_JNI: jint = -4;

fn with_decoder<R>(handle: jlong, f: impl FnOnce(&mut Decoder) -> R) -> Option<R> {
    let mut guard = DECODERS.lock().ok()?;
    guard.as_mut()?.get_mut(&handle).map(f)
}

/// A new decoder for `cookie`; 0 when the cookie does not parse. The reason goes to `lastError`.
#[no_mangle]
pub extern "system" fn Java_com_shilapi_xcertplay_media_ApacDecoder_nativeOpen(
    env: JNIEnv,
    _class: JClass,
    cookie: JByteArray,
) -> jlong {
    let Ok(cookie) = env.convert_byte_array(&cookie) else { return 0 };
    match Decoder::from_cookie(&cookie) {
        Ok(decoder) => {
            let handle = NEXT.fetch_add(1, Ordering::Relaxed);
            let Ok(mut guard) = DECODERS.lock() else { return 0 };
            guard.get_or_insert_with(HashMap::new).insert(handle, decoder);
            set_error(String::new());
            handle
        }
        Err(error) => {
            set_error(format!("{error:?}"));
            0
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Field 18 of the first APAP packet, 19.12 (Apple Music, index 66): Atmos 5.1.2, family 194.
    const COOKIE_512: [u8; 34] = [
        0x00, 0x00, 0x00, 0x22, 0x64, 0x61, 0x70, 0x61, 0x00, 0x00, 0x00, 0x00, 0x08, 0x00, 0x7c, 0x81, 0x80, 0x10,
        0x04, 0x20, 0x00, 0x52, 0x19, 0x20, 0x18, 0x40, 0x01, 0x34, 0x03, 0x20, 0xe0, 0x06, 0x46, 0x00,
    ];

    #[test]
    fn five_one_two_opens_with_its_own_layout() {
        let decoder = Decoder::from_cookie(&COOKIE_512).expect("apac-core with tagged layouts");
        let info = decoder.info();
        assert_eq!(info.channel_count, 8);
        assert_eq!(info.sample_rate_hz, 48000);
        assert_eq!(info.layout.tag, (194 << 16) | 8);
    }
}

/// [sample rate, channel count, frames per packet, layout tag] of an open decoder; zeros when the handle is unknown.
/// The tag's high 16 bits are the layout family (128 7.1, 194 Atmos 5.1.2, 192 7.1.4, …).
#[no_mangle]
pub extern "system" fn Java_com_shilapi_xcertplay_media_ApacDecoder_nativeInfo<'a>(
    env: JNIEnv<'a>,
    _class: JClass,
    handle: jlong,
) -> jni::objects::JIntArray<'a> {
    let info = with_decoder(handle, |d| {
        let i = d.info();
        [i.sample_rate_hz as jint, i.channel_count as jint, i.frame_samples as jint, i.layout.tag as jint]
    })
    .unwrap_or([0, 0, 0, 0]);
    let array = env.new_int_array(4).unwrap_or_default();
    let _ = env.set_int_array_region(&array, 0, &info);
    array
}

/// Decode `packet` into `out` (frames × channels, interleaved). Returns the frames written, or a negative error.
#[no_mangle]
pub extern "system" fn Java_com_shilapi_xcertplay_media_ApacDecoder_nativeDecode(
    env: JNIEnv,
    _class: JClass,
    handle: jlong,
    packet: JByteArray,
    out: JFloatArray,
) -> jint {
    let Ok(packet) = env.convert_byte_array(&packet) else { return ERR_JNI };
    let Ok(capacity) = env.get_array_length(&out) else { return ERR_JNI };
    let result = with_decoder(handle, |d| {
        let channels = d.info().channel_count as usize;
        let needed = 1024 * channels;
        if (capacity as usize) < needed {
            return Err(ERR_BUFFER);
        }
        let mut pcm = vec![0f32; needed];
        match d.decode(&packet, &mut pcm) {
            Ok(_) => Ok(pcm),
            Err(error) => {
                set_error(format!("{error:?}"));
                Err(ERR_DECODE)
            }
        }
    });
    match result {
        None => ERR_NO_DECODER,
        Some(Err(code)) => code,
        Some(Ok(pcm)) => {
            if env.set_float_array_region(&out, 0, &pcm).is_err() {
                return ERR_JNI;
            }
            1024
        }
    }
}

#[no_mangle]
pub extern "system" fn Java_com_shilapi_xcertplay_media_ApacDecoder_nativeClose(
    _env: JNIEnv,
    _class: JClass,
    handle: jlong,
) {
    if let Ok(mut guard) = DECODERS.lock() {
        if let Some(map) = guard.as_mut() {
            map.remove(&handle);
        }
    }
}

static LAST_ERROR: Mutex<String> = Mutex::new(String::new());

fn set_error(message: String) {
    if let Ok(mut last) = LAST_ERROR.lock() {
        *last = message;
    }
}

/// The last open or decode failure, for the session log.
#[no_mangle]
pub extern "system" fn Java_com_shilapi_xcertplay_media_ApacDecoder_nativeLastError<'a>(
    env: JNIEnv<'a>,
    _class: JClass,
) -> jni::objects::JString<'a> {
    let message = LAST_ERROR.lock().map(|m| m.clone()).unwrap_or_default();
    env.new_string(message).unwrap_or_default()
}

/// Where a magic cookie may sit in `data`: up to 16 (offset, length, channels) triples, shortest first at each
/// offset, for every slice from `max_offset` bytes in that parses as an APAC configuration a decoder accepts.
/// For finding the configuration inside a stream whose framing is not known yet.
#[no_mangle]
pub extern "system" fn Java_com_shilapi_xcertplay_media_ApacDecoder_nativeFindCookies<'a>(
    env: JNIEnv<'a>,
    _class: JClass,
    data: JByteArray,
    max_offset: jint,
) -> jni::objects::JIntArray<'a> {
    let bytes = env.convert_byte_array(&data).unwrap_or_default();
    let mut found: Vec<jint> = Vec::new();
    let last_offset = (max_offset.max(0) as usize).min(bytes.len());
    'outer: for offset in 0..last_offset {
        let rest = &bytes[offset..];
        for length in 8..=rest.len().min(1024) {
            if let Ok(config) = Config::parse(&rest[..length]) {
                if let Ok(decoder) = Decoder::new(&config) {
                    found.extend_from_slice(&[offset as jint, length as jint, decoder.info().channel_count as jint]);
                    if found.len() >= 48 {
                        break 'outer;
                    }
                    break;
                }
            }
        }
    }
    let array = env.new_int_array(found.len() as i32).unwrap_or_default();
    let _ = env.set_int_array_region(&array, 0, &found);
    array
}
