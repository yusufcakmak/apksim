#!/usr/bin/env python3
"""Exercise the Mac loader's Android LP64 POSIX timer ABI."""
import ctypes as c
from pathlib import Path
import threading
import time

lib = c.CDLL(str(Path(__file__).resolve().parents[1] / "work/runtime/libelfloader.dylib"))
lib.bionic_lookup.restype = c.c_void_p
word, ptr = c.c_size_t, c.c_void_p
callback = c.CFUNCTYPE(None, word)


class Event(c.Structure):
    _fields_ = [("value", word), ("signo", c.c_int), ("notify", c.c_int),
                ("function", callback), ("attr", ptr), ("pad", c.c_byte * 32)]


def function(name, *args):
    address = lib.bionic_lookup(("timer_" + name).encode())
    assert address, name
    return c.CFUNCTYPE(c.c_int, *args)(address)


create = function("create", c.c_int, ptr, ptr)
arm = function("settime", word, c.c_int, ptr, ptr)
read = function("gettime", word, ptr)
delete = function("delete", word)
spec = c.c_long * 4
handle = word()
values = []
ready = threading.Event()


@callback
def tick(value):
    values.append(value)
    ready.set()


event = Event(1234, 0, 2, tick, None)
assert create(1, c.byref(event), c.byref(handle)) == 0
assert arm(handle, 0, spec(0, 0, 0, 10**9), None) == -1
assert arm(handle, 0, spec(0, 0, 0, 20000000), None) == 0
assert ready.wait(2) and values == [1234]
ready.clear()
assert arm(handle, 0, spec(0, 20000000, 0, 10000000), None) == 0
assert ready.wait(2)
ready.clear()
assert ready.wait(2)
old = spec()
assert arm(handle, 0, spec(), old) == 0 and old[1] == 20000000
time.sleep(.03)
ready.clear()
assert not ready.wait(.06)
assert delete(handle) == 0 and read(handle, old) == -1
assert create(1, None, c.byref(handle)) == -1
event.notify = 1
assert create(0, c.byref(event), c.byref(handle)) == 0
assert arm(handle, 1, spec(0, 0, int(time.time()) + 10, 0), None) == 0
assert read(handle, old) == 0 and 7 <= old[2] <= 10
assert delete(handle) == 0
print("POSIX timer checks passed")
