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
    match open(&cookie) {
        Ok((decoder, note)) => {
            let handle = NEXT.fetch_add(1, Ordering::Relaxed);
            let Ok(mut guard) = DECODERS.lock() else { return 0 };
            guard.get_or_insert_with(HashMap::new).insert(handle, decoder);
            set_error(note);
            handle
        }
        Err(error) => {
            set_error(error);
            0
        }
    }
}

/// Layout families apac-core 0.4.0 does not accept for a channel count whose element structure (and so the
/// bitstream) is the same as one it does: (cookie family, channels, family to declare instead).
/// 194 is 5.1.2 (index 66, 19.12 on the car): CPE SCE LFE CPE CPE, the same elements as 7.1 (128); the decoder
/// then outputs L R C LFE Ls Rs and the top pair in element order. 5.1 (124, C L R Ls Rs LFE) has other elements
/// and is not aliased.
const FAMILY_ALIASES: &[(u64, u64, u64)] = &[(194, 8, 128)];

/// A decoder for `cookie`, declaring an aliased layout family when that is the only rejection.
/// The note (empty, or what was aliased) goes to `lastError` on success.
fn open(cookie: &[u8]) -> Result<(Decoder, String), String> {
    let first = match Decoder::from_cookie(cookie) {
        Ok(decoder) => return Ok((decoder, String::new())),
        Err(error) => format!("{error:?}"),
    };
    let Some((family, bit, expected)) = family_rejection(&first) else { return Err(first) };
    let Ok(config) = Config::parse(cookie) else { return Err(first) };
    drop(config);
    let Some(&(_, count, alias)) = FAMILY_ALIASES.iter().find(|(f, _, a)| *f == family && *a == expected) else {
        return Err(first);
    };
    let mut patched = cookie.to_vec();
    if bit + 16 > patched.len() * 8 || read_bits(&patched, bit, 16) != family {
        return Err(first);
    }
    write_bits(&mut patched, bit, 16, alias);
    match Decoder::from_cookie(&patched) {
        Ok(decoder) if decoder.info().channel_count as u64 == count => Ok((
            decoder,
            format!("layout family {family} declared as {alias} at cookie bit {bit} ({count} channels)"),
        )),
        Ok(_) => Err(first),
        Err(error) => Err(format!("{first}; with family {alias}: {error:?}")),
    }
}

/// (family, bit, expected) from "components[0].layout_family=194 at cookie bit 187 (expected 128)", when that is
/// the only rejected field.
fn family_rejection(message: &str) -> Option<(u64, usize, u64)> {
    const KEY: &str = "components[0].layout_family=";
    let start = message.find(KEY)? + KEY.len();
    let rest = &message[start..];
    let family: u64 = rest.split(' ').next()?.parse().ok()?;
    let bit: usize = rest.split("cookie bit ").nth(1)?.split(' ').next()?.parse().ok()?;
    let expected: u64 = rest.split("(expected ").nth(1)?.split(')').next()?.parse().ok()?;
    // Another rejected field would follow the first, separated by "; " or ", ".
    let tail = rest.split(')').nth(1).unwrap_or("");
    if tail.contains('=') { return None; }
    Some((family, bit, expected))
}

fn read_bits(bytes: &[u8], offset: usize, count: usize) -> u64 {
    (0..count).fold(0, |value, i| {
        let k = offset + i;
        (value << 1) | u64::from((bytes[k / 8] >> (7 - k % 8)) & 1)
    })
}

fn write_bits(bytes: &mut [u8], offset: usize, count: usize, value: u64) {
    for i in 0..count {
        let k = offset + i;
        let bit = ((value >> (count - 1 - i)) & 1) as u8;
        bytes[k / 8] = (bytes[k / 8] & !(1 << (7 - k % 8))) | (bit << (7 - k % 8));
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Field 18 of the first APAP packet, 19.12 (Apple Music, index 66).
    const COOKIE_512: [u8; 34] = [
        0x00, 0x00, 0x00, 0x22, 0x64, 0x61, 0x70, 0x61, 0x00, 0x00, 0x00, 0x00, 0x08, 0x00, 0x7c, 0x81, 0x80, 0x10,
        0x04, 0x20, 0x00, 0x52, 0x19, 0x20, 0x18, 0x40, 0x01, 0x34, 0x03, 0x20, 0xe0, 0x06, 0x46, 0x00,
    ];

    #[test]
    fn five_one_two_opens_as_eight_channels() {
        assert!(Decoder::from_cookie(&COOKIE_512).is_err());
        let (decoder, note) = open(&COOKIE_512).expect("aliased");
        assert_eq!(decoder.info().channel_count, 8);
        assert!(note.contains("194 declared as 128"), "{note}");
    }

    #[test]
    fn reads_the_rejection() {
        let m = "DecodeError { operation: \"SQ decoder\", message: \"unsupported configuration: components[0].layout_family=194 at cookie bit 187 (expected 128)\", bit_offset: None }";
        assert_eq!(family_rejection(m), Some((194, 187, 128)));
    }
}

/// [sample rate, channel count, frames per packet] of an open decoder; empty when the handle is unknown.
#[no_mangle]
pub extern "system" fn Java_com_shilapi_xcertplay_media_ApacDecoder_nativeInfo<'a>(
    env: JNIEnv<'a>,
    _class: JClass,
    handle: jlong,
) -> jni::objects::JIntArray<'a> {
    let info = with_decoder(handle, |d| {
        let i = d.info();
        [i.sample_rate_hz as jint, i.channel_count as jint, i.frame_samples as jint]
    })
    .unwrap_or([0, 0, 0]);
    let array = env.new_int_array(3).unwrap_or_default();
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
