"""Optional playback of the phone's microphone on the PC speakers."""
import logging
import threading

import numpy as np

log = logging.getLogger("audio")


class AudioPlayer:
    def __init__(self):
        self.enabled = False
        self._stream = None
        self._fmt = None
        self._buf = bytearray()
        self._lock = threading.Lock()
        self._channels = 2

    def _callback(self, outdata, frames, time_info, status):
        need = frames * self._channels * 2
        with self._lock:
            chunk = bytes(self._buf[:need])
            del self._buf[:need]
        if len(chunk) < need:
            chunk += b"\x00" * (need - len(chunk))
        outdata[:] = chunk

    def _open(self, rate, channels):
        self.close()
        try:
            import sounddevice as sd

            self._channels = channels
            self._stream = sd.RawOutputStream(
                samplerate=rate, channels=channels, dtype="int16", callback=self._callback
            )
            self._stream.start()
            self._fmt = (rate, channels)
        except Exception as exc:
            log.warning("audio output unavailable: %s", exc)
            self._stream = None
            self._fmt = (rate, channels)

    def push(self, frame):
        if not self.enabled:
            return
        rate, channels = frame.sample_rate, len(frame.layout.channels)
        if self._fmt != (rate, channels):
            self._open(rate, channels)
        if self._stream is None:
            return
        data = frame.to_ndarray().astype(np.int16).tobytes()
        limit = rate * channels * 2 // 2  # keep at most ~0.5 s buffered
        with self._lock:
            self._buf += data
            if len(self._buf) > limit:
                del self._buf[: len(self._buf) - limit]

    def close(self):
        s, self._stream = self._stream, None
        self._fmt = None
        if s is not None:
            try:
                s.stop()
                s.close()
            except Exception:
                pass
        with self._lock:
            self._buf.clear()
