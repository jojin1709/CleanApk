use sha1::{Digest, Sha1};

/// Minimum valid DEX header size (0x70 = 112 bytes).
pub const DEX_HEADER_SIZE: usize = 0x70;

/// Recomputes the DEX SHA-1 signature and Adler-32 checksum in-place.
///
/// According to the Android DEX format specification:
/// 1. `signature` at `0x0C..0x20` (20 bytes) is the SHA-1 digest of `0x20..file_size`.
/// 2. `checksum` at `0x08..0x0C` (4 bytes LE) is the Adler-32 checksum of `0x0C..file_size`.
pub fn recalculate_checksums(dex: &mut [u8], file_size: usize) -> Result<(), String> {
    if file_size < DEX_HEADER_SIZE || file_size > dex.len() {
        return Err(format!(
            "Invalid file_size {} for buffer of length {}",
            file_size,
            dex.len()
        ));
    }

    // 1. Recompute SHA-1 signature over 0x20..file_size and write to 0x0C..0x20.
    let mut hasher = Sha1::new();
    hasher.update(&dex[0x20..file_size]);
    let digest = hasher.finalize();
    dex[0x0C..0x20].copy_from_slice(&digest);

    // 2. Recompute Adler-32 checksum over 0x0C..file_size and write to 0x08..0x0C.
    let checksum = adler::adler32_slice(&dex[0x0C..file_size]);
    dex[0x08..0x0C].copy_from_slice(&checksum.to_le_bytes());

    Ok(())
}
