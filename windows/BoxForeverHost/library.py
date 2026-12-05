"""Read-only catalog of original Xbox disc images on Windows."""

import ctypes
from ctypes import wintypes
from dataclasses import dataclass
import hashlib
import msvcrt
import os
from pathlib import Path
import re
import stat
import struct


kernel = ctypes.WinDLL("kernel32", use_last_error=True)
kernel.CreateFileW.argtypes = [wintypes.LPCWSTR, wintypes.DWORD, wintypes.DWORD, wintypes.LPVOID,
                               wintypes.DWORD, wintypes.DWORD, wintypes.HANDLE]
kernel.CreateFileW.restype = wintypes.HANDLE
kernel.CloseHandle.argtypes = [wintypes.HANDLE]
kernel.GetFinalPathNameByHandleW.argtypes = [wintypes.HANDLE, wintypes.LPWSTR, wintypes.DWORD, wintypes.DWORD]
kernel.GetFinalPathNameByHandleW.restype = wintypes.DWORD
kernel.GetFileInformationByHandleEx.argtypes = [wintypes.HANDLE, ctypes.c_int, wintypes.LPVOID, wintypes.DWORD]
kernel.GetFileInformationByHandleEx.restype = wintypes.BOOL
INVALID_HANDLE = ctypes.c_void_p(-1).value
DISK_MAGIC = b"MICROSOFT*XBOX*MEDIA"


def open_image(path):
    # Share reads only while inspecting or serving a range. Metadata and bytes come from the same handle.
    handle = kernel.CreateFileW(str(path), 0x80000000, 1, None, 3, 0x08000000, None)
    if handle == INVALID_HANDLE:
        raise ctypes.WinError(ctypes.get_last_error())
    try:
        fd = msvcrt.open_osfhandle(handle, os.O_RDONLY | os.O_BINARY)
    except OSError:
        kernel.CloseHandle(handle)
        raise
    return os.fdopen(fd, "rb", buffering=0)


def final_path(file):
    handle = msvcrt.get_osfhandle(file.fileno())
    buffer = ctypes.create_unicode_buffer(32768)
    length = kernel.GetFinalPathNameByHandleW(handle, buffer, len(buffer), 0)
    if not 0 < length < len(buffer):
        raise OSError("Не удалось определить путь файла.")
    return Path(buffer.value)


def file_version(file):
    handle = msvcrt.get_osfhandle(file.fileno())
    basic = ctypes.create_string_buffer(40)  # FILE_BASIC_INFO
    identity = ctypes.create_string_buffer(24)  # FILE_ID_INFO
    if not (kernel.GetFileInformationByHandleEx(handle, 0, basic, len(basic)) and
            kernel.GetFileInformationByHandleEx(handle, 18, identity, len(identity))):
        raise ctypes.WinError(ctypes.get_last_error())
    creation, _, write, change = struct.unpack_from("<4q", basic.raw)
    size = os.fstat(file.fileno()).st_size
    # Ignore last access time, which can change during streaming.
    return size, identity.raw + struct.pack("<4q", creation, write, change, size)


def xbox_disc(file, size):
    # XISO root table, using the same volume descriptor as the Android reader.
    file.seek(32 * 2048)
    descriptor = file.read(28)
    if len(descriptor) != 28 or not descriptor.startswith(DISK_MAGIC):
        return False
    sector, length = struct.unpack_from("<II", descriptor, len(DISK_MAGIC))
    start = sector * 2048
    if start == 0 or not 14 <= length <= 1024 * 1024 or start + length > size:
        return False
    file.seek(start)
    root = file.read(length)
    pending = [0]
    visited = set()
    while pending and len(visited) <= 8192:
        offset = pending.pop()
        if offset in visited or offset + 14 > len(root):
            continue
        visited.add(offset)
        left, right, data_sector, data_size, flags, name_length = struct.unpack_from("<HHIIBB", root, offset)
        name = root[offset + 14:offset + 14 + name_length]
        if not flags & 0x10 and name_length == 11 and name.lower() == b"default.xbe":
            image_offset = data_sector * 2048
            if data_size >= 4 and image_offset + data_size <= size:
                file.seek(image_offset)
                return file.read(4) == b"XBEH"
        pending.extend(item * 4 for item in (left, right) if item)
    return False


@dataclass(frozen=True)
class Image:
    id: str
    name: str
    path: Path
    size: int
    version: bytes
    etag: str

    def public(self):
        return {"id": self.id, "name": self.name, "size": self.size, "version": self.etag.strip('"')}


def catalog(folder, previous):
    root = Path(folder).resolve(strict=True)
    if not root.is_dir() or not re.fullmatch(r"[A-Za-z]:", root.drive):
        raise OSError("Выберите папку на локальном диске Windows.")
    # Resolve each open handle against this fixed directory, including after a rename or junction swap.
    boundary = Path("\\\\?\\" + str(root))
    images = {}
    for parent, directories, files in os.walk(root, followlinks=False):
        directories[:] = [name for name in directories if not reparse(Path(parent) / name)]
        for name in files:
            path = Path(parent) / name
            if path.suffix.casefold() not in {".iso", ".xiso"} or reparse(path):
                continue
            if any(ord(char) < 32 or ord(char) == 127 for char in name):
                continue
            relative = path.relative_to(root).as_posix().casefold()
            key = hashlib.sha256(relative.encode()).hexdigest()[:32]
            try:
                with open_image(path) as file:
                    resolved = final_path(file)
                    if not inside(resolved, boundary):
                        continue
                    size, version = file_version(file)
                    known = previous.get(key)
                    if known is not None and known.version == version and known.path == path:
                        images[key] = known
                        continue
                    if xbox_disc(file, size):
                        etag = '"' + hashlib.sha256(version).hexdigest() + '"'
                        images[key] = Image(key, name, path, size, version, etag)
            except OSError:
                continue
            if len(images) >= 5000:
                return boundary, images
    return boundary, images


def reparse(path):
    try:
        return bool(path.lstat().st_file_attributes & stat.FILE_ATTRIBUTE_REPARSE_POINT)
    except OSError:
        return True


def inside(path, boundary):
    # Case-sensitive comparison rejects sibling folders on case-sensitive NTFS directories.
    return len(path.parts) > len(boundary.parts) and path.parts[:len(boundary.parts)] == boundary.parts
