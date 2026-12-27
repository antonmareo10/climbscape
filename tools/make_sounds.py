"""Synthesizes the app's two UI sounds (mono, 48 kHz, 16-bit WAV). Run: python tools/make_sounds.py"""
import math
import struct
import wave

SR = 48000


def bell(freq, dur, amp, decay):
    out = []
    for i in range(int(SR * dur)):
        t = i / SR
        env = math.exp(-t / decay) * min(1.0, t / 0.004)
        s = math.sin(2 * math.pi * freq * t) + 0.35 * math.sin(2 * math.pi * 2.0 * freq * t) * math.exp(-t / (decay * 0.5))
        s += 0.12 * math.sin(2 * math.pi * 3.01 * freq * t) * math.exp(-t / (decay * 0.3))
        out.append(amp * env * s / 1.47)
    return out


def mix(*parts):
    n = max(off + len(p) for off, p in parts)
    buf = [0.0] * n
    for off, p in parts:
        for i, v in enumerate(p):
            buf[off + i] += v
    return buf


def write(path, samples):
    peak = max(1e-9, max(abs(v) for v in samples))
    gain = min(1.0, 0.9 / peak)
    with wave.open(path, "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(SR)
        w.writeframes(b"".join(struct.pack("<h", int(max(-1, min(1, v * gain)) * 32767)) for v in samples))


# summit: two rising bell notes (C6 then G6), like a small summit bell
summit = mix((0, bell(1046.5, 1.6, 0.8, 0.45)), (int(0.16 * SR), bell(1568.0, 1.8, 0.7, 0.55)))
write("app/src/main/assets/audio/summit.wav", summit)
# start: a short, soft two-note lift (G5 then C6)
start = mix((0, bell(784.0, 0.45, 0.45, 0.10)), (int(0.07 * SR), bell(1046.5, 0.55, 0.45, 0.12)))
write("app/src/main/assets/audio/start.wav", start)
print("ok")
