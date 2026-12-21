#!/usr/bin/env python3
"""Exercise the Mac loader's Android mutex ABI across independently mapped processes."""
import ctypes as c
import mmap
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import time


def exercise(path, child):
    lib = c.CDLL(str(Path(__file__).resolve().parents[1] / "work/runtime/libelfloader.dylib"))
    lib.bionic_lookup.restype = c.c_void_p

    def call(name, *args):
        address = lib.bionic_lookup(("pthread_mutex" + name).encode())
        if not address:
            raise RuntimeError(name)
        fn = c.CFUNCTYPE(c.c_int, c.c_void_p, *[type(arg) for arg in args[1:]])(address)
        return fn(*args)

    with open(path, "r+b") as file, mmap.mmap(file.fileno(), 4096) as data:
        mutex = c.addressof(c.c_char.from_buffer(data, 4))  # bionic permits 4 mod 8
        if child:
            assert call("_trylock", mutex) == 16  # Android EBUSY
            data[64] = 1
            assert call("_lock", mutex) == 0
            assert data[65] == 1
            data[66] = 1
            assert call("_unlock", mutex) == 0
            return

        attr = c.c_long()
        value = c.c_int()
        assert call("attr_init", c.addressof(attr)) == 0
        assert call("attr_setpshared", c.addressof(attr), c.c_int(2)) == 22
        assert call("attr_setpshared", c.addressof(attr), c.c_int(1)) == 0
        assert call("attr_setprotocol", c.addressof(attr), c.c_int(0)) == 0
        assert call("attr_getpshared", c.addressof(attr), c.pointer(value)) == 0 and value.value == 1
        assert call("_init", mutex, c.pointer(attr)) == 0
        assert call("_lock", mutex) == 0
        proc = subprocess.Popen([sys.executable, __file__, path])
        try:
            deadline = time.monotonic() + 10
            while not data[64] and proc.poll() is None and time.monotonic() < deadline:
                time.sleep(0.01)
            assert data[64] and not data[66]
            data[65] = 1
            assert call("_unlock", mutex) == 0
            assert proc.wait(timeout=5) == 0 and data[66]
        finally:
            if proc.poll() is None:
                proc.kill()
                proc.wait()
        assert call("_destroy", mutex) == 0
        assert call("attr_destroy", c.addressof(attr)) == 0


if __name__ == "__main__":
    if not __debug__:
        sys.exit("Run without -O")
    if len(sys.argv) == 2:
        exercise(sys.argv[1], True)
    else:
        with tempfile.NamedTemporaryFile() as file:
            os.ftruncate(file.fileno(), 4096)
            exercise(file.name, False)
        print("PASS: process-shared mutex, contention, handoff and visibility")
