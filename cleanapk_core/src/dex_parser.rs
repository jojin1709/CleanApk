use crate::checksum::DEX_HEADER_SIZE;

const DEX_MAGIC_PREFIX: &[u8; 4] = b"dex\n";
const ENDIAN_CONSTANT: u32 = 0x1234_5678;

/// Parsed DEX file header fields needed for bytecode analysis and patching.
#[derive(Debug, Clone)]
pub struct DexHeader {
    pub magic: [u8; 8],
    pub checksum: u32,
    pub signature: [u8; 20],
    pub file_size: u32,
    pub header_size: u32,
    pub endian_tag: u32,
    pub string_ids_size: u32,
    pub string_ids_off: u32,
    pub type_ids_size: u32,
    pub type_ids_off: u32,
    pub proto_ids_size: u32,
    pub proto_ids_off: u32,
    pub method_ids_size: u32,
    pub method_ids_off: u32,
    pub class_defs_size: u32,
    pub class_defs_off: u32,
}

#[derive(Debug, Clone, Copy)]
pub struct MethodId {
    pub class_idx: u16,
    pub proto_idx: u16,
    pub name_idx: u32,
}

#[derive(Debug, Clone, Copy)]
pub struct ClassDef {
    pub class_idx: u32,
    pub class_data_off: u32,
}

#[derive(Debug, Clone, Copy)]
pub struct EncodedMethod {
    pub method_idx: u32,
    pub access_flags: u32,
    pub code_off: u32,
}

/// Bounds-checked little-endian `u16` reader.
#[inline]
pub fn read_u16_le(buf: &[u8], offset: usize) -> Result<u16, String> {
    let end = offset
        .checked_add(2)
        .ok_or_else(|| "u16 offset overflow".to_string())?;
    let slice = buf
        .get(offset..end)
        .ok_or_else(|| format!("u16 out of bounds at offset {offset}"))?;
    Ok(u16::from_le_bytes([slice[0], slice[1]]))
}

/// Bounds-checked little-endian `u32` reader.
#[inline]
pub fn read_u32_le(buf: &[u8], offset: usize) -> Result<u32, String> {
    let end = offset
        .checked_add(4)
        .ok_or_else(|| "u32 offset overflow".to_string())?;
    let slice = buf
        .get(offset..end)
        .ok_or_else(|| format!("u32 out of bounds at offset {offset}"))?;
    Ok(u32::from_le_bytes([slice[0], slice[1], slice[2], slice[3]]))
}

/// Bounds-checked ULEB128 reader (max 5 bytes per DEX spec).
pub fn read_uleb128(buf: &[u8], offset: &mut usize) -> Result<u32, String> {
    let mut result: u32 = 0;
    for shift in (0..35).step_by(7) {
        let byte = *buf
            .get(*offset)
            .ok_or_else(|| format!("ULEB128 out of bounds at offset {}", *offset))?;
        *offset += 1;
        result |= ((byte & 0x7f) as u32) << shift;
        if (byte & 0x80) == 0 {
            return Ok(result);
        }
    }
    Err(format!("Malformed ULEB128 exceeding 5 bytes near offset {}", *offset))
}

impl DexHeader {
    /// Parses and validates the DEX header from a byte slice.
    pub fn parse(buf: &[u8]) -> Result<Self, String> {
        if buf.len() < DEX_HEADER_SIZE {
            return Err(format!(
                "Buffer too small for DEX header: {} bytes",
                buf.len()
            ));
        }

        let mut magic = [0u8; 8];
        magic.copy_from_slice(&buf[0x00..0x08]);
        if &magic[0..4] != DEX_MAGIC_PREFIX || magic[7] != 0 {
            return Err("Invalid DEX magic bytes".to_string());
        }

        let checksum = read_u32_le(buf, 0x08)?;
        let mut signature = [0u8; 20];
        signature.copy_from_slice(&buf[0x0C..0x20]);

        let file_size = read_u32_le(buf, 0x20)?;
        if (file_size as usize) < DEX_HEADER_SIZE || (file_size as usize) > buf.len() {
            return Err(format!(
                "Invalid DEX file_size {} for buffer length {}",
                file_size,
                buf.len()
            ));
        }

        let header_size = read_u32_le(buf, 0x24)?;
        if (header_size as usize) < DEX_HEADER_SIZE {
            return Err(format!("Unexpected DEX header_size: {header_size}"));
        }

        let endian_tag = read_u32_le(buf, 0x28)?;
        if endian_tag != ENDIAN_CONSTANT {
            return Err(format!("Unsupported DEX endian_tag: {endian_tag:#x}"));
        }

        Ok(Self {
            magic,
            checksum,
            signature,
            file_size,
            header_size,
            endian_tag,
            string_ids_size: read_u32_le(buf, 0x38)?,
            string_ids_off: read_u32_le(buf, 0x3C)?,
            type_ids_size: read_u32_le(buf, 0x40)?,
            type_ids_off: read_u32_le(buf, 0x44)?,
            proto_ids_size: read_u32_le(buf, 0x48)?,
            proto_ids_off: read_u32_le(buf, 0x4C)?,
            method_ids_size: read_u32_le(buf, 0x58)?,
            method_ids_off: read_u32_le(buf, 0x5C)?,
            class_defs_size: read_u32_le(buf, 0x60)?,
            class_defs_off: read_u32_le(buf, 0x64)?,
        })
    }

    /// Reads the MUTF-8/UTF-8 string at `string_idx`.
    pub fn get_string<'a>(&self, buf: &'a [u8], string_idx: u32) -> Result<&'a str, String> {
        if string_idx >= self.string_ids_size {
            return Err(format!("string_idx {string_idx} out of range"));
        }
        let item_off = (self.string_ids_off as usize)
            .checked_add((string_idx as usize) * 4)
            .ok_or_else(|| "string_id offset overflow".to_string())?;
        let data_off = read_u32_le(buf, item_off)? as usize;
        let mut cursor = data_off;
        let _utf16_len = read_uleb128(buf, &mut cursor)?;

        let start = cursor;
        while cursor < buf.len() && buf[cursor] != 0 {
            cursor += 1;
        }
        if cursor >= buf.len() {
            return Err(format!("Unterminated string_data_item at {data_off}"));
        }
        std::str::from_utf8(&buf[start..cursor])
            .map_err(|_| format!("Non-UTF8 string_data_item at {data_off}"))
    }

    /// Reads the type descriptor string (e.g. `"Lcom/example/Foo;"`, `"V"`, `"Z"`) at `type_idx`.
    pub fn get_type_descriptor<'a>(&self, buf: &'a [u8], type_idx: u32) -> Result<&'a str, String> {
        if type_idx >= self.type_ids_size {
            return Err(format!("type_idx {type_idx} out of range"));
        }
        let off = (self.type_ids_off as usize)
            .checked_add((type_idx as usize) * 4)
            .ok_or_else(|| "type_id offset overflow".to_string())?;
        let descriptor_idx = read_u32_le(buf, off)?;
        self.get_string(buf, descriptor_idx)
    }

    /// Reads the `return_type_idx` for a `proto_idx`.
    pub fn get_proto_return_type_idx(&self, buf: &[u8], proto_idx: u32) -> Result<u32, String> {
        if proto_idx >= self.proto_ids_size {
            return Err(format!("proto_idx {proto_idx} out of range"));
        }
        let off = (self.proto_ids_off as usize)
            .checked_add((proto_idx as usize) * 12)
            .ok_or_else(|| "proto_id offset overflow".to_string())?;
        read_u32_le(buf, off + 4)
    }

    /// Reads `MethodId` at `method_idx`.
    pub fn get_method_id(&self, buf: &[u8], method_idx: u32) -> Result<MethodId, String> {
        if method_idx >= self.method_ids_size {
            return Err(format!("method_idx {method_idx} out of range"));
        }
        let off = (self.method_ids_off as usize)
            .checked_add((method_idx as usize) * 8)
            .ok_or_else(|| "method_id offset overflow".to_string())?;
        Ok(MethodId {
            class_idx: read_u16_le(buf, off)?,
            proto_idx: read_u16_le(buf, off + 2)?,
            name_idx: read_u32_le(buf, off + 4)?,
        })
    }

    /// Reads `ClassDef` at `class_def_idx`.
    pub fn get_class_def(&self, buf: &[u8], class_def_idx: u32) -> Result<ClassDef, String> {
        if class_def_idx >= self.class_defs_size {
            return Err(format!("class_def_idx {class_def_idx} out of range"));
        }
        let off = (self.class_defs_off as usize)
            .checked_add((class_def_idx as usize) * 32)
            .ok_or_else(|| "class_def offset overflow".to_string())?;
        Ok(ClassDef {
            class_idx: read_u32_le(buf, off)?,
            class_data_off: read_u32_le(buf, off + 24)?,
        })
    }

    /// Parses all direct and virtual methods from a `class_data_item` at `class_data_off`.
    pub fn parse_class_methods(
        &self,
        buf: &[u8],
        class_data_off: u32,
    ) -> Result<Vec<EncodedMethod>, String> {
        if class_data_off == 0 {
            return Ok(Vec::new());
        }
        let mut cursor = class_data_off as usize;
        if cursor >= buf.len() {
            return Err(format!("class_data_off {class_data_off} out of bounds"));
        }

        let static_fields_size = read_uleb128(buf, &mut cursor)?;
        let instance_fields_size = read_uleb128(buf, &mut cursor)?;
        let direct_methods_size = read_uleb128(buf, &mut cursor)?;
        let virtual_methods_size = read_uleb128(buf, &mut cursor)?;

        // Skip static and instance fields.
        for _ in 0..(static_fields_size + instance_fields_size) {
            let _field_idx_diff = read_uleb128(buf, &mut cursor)?;
            let _access_flags = read_uleb128(buf, &mut cursor)?;
        }

        let total_methods = (direct_methods_size as usize).saturating_add(virtual_methods_size as usize);
        let mut methods = Vec::with_capacity(total_methods.min(4096));

        for count in [direct_methods_size, virtual_methods_size] {
            let mut current_method_idx: u32 = 0;
            for _ in 0..count {
                let diff = read_uleb128(buf, &mut cursor)?;
                current_method_idx = current_method_idx
                    .checked_add(diff)
                    .ok_or_else(|| "method_idx overflow in class_data_item".to_string())?;
                let access_flags = read_uleb128(buf, &mut cursor)?;
                let code_off = read_uleb128(buf, &mut cursor)?;
                methods.push(EncodedMethod {
                    method_idx: current_method_idx,
                    access_flags,
                    code_off,
                });
            }
        }

        Ok(methods)
    }
}
