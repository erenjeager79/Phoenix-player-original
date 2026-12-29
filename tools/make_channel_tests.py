"""Channel identification test signals (48 kHz, 16-bit FLAC, standard FLAC/WAVE channel order).
Channel k (1-based) plays k short beeps then a 1.2 s voice-band noise burst, only on that channel.
LFE (channel 4) plays 4 low pulses then low rumble (LFE is low-passed by every decoder/renderer)."""
import numpy as np, soundfile as sf, sys, os
from scipy.signal import butter, sosfilt
SR = 48000
rng = np.random.default_rng(1234)
def beeps(n, f=1000.0, dur=.06, gap=.14, amp=.1):
    one = np.zeros(int(SR*(dur+gap)), np.float32); t = np.arange(int(SR*dur))/SR
    env = np.sin(np.pi*t/dur)**2
    one[:len(t)] = amp*env*np.sin(2*np.pi*f*t); return np.tile(one, n)
def noise(dur, lo, hi, rms):
    x = rng.standard_normal(int(SR*dur)).astype(np.float64)
    x = sosfilt(butter(4, [lo, hi], 'bandpass', fs=SR, output='sos'), x)
    fade = int(SR*.02); w = np.ones(len(x)); w[:fade] = np.linspace(0,1,fade); w[-fade:] = np.linspace(1,0,fade)
    x = x*w; return (x/np.sqrt(np.mean(x**2))*rms).astype(np.float32)
def make(count, roles, path):
    segs = []
    for k in range(count):
        if roles[k] == 'LFE':
            sig = np.concatenate([beeps(k+1, f=50, dur=.25, gap=.2, amp=.25), np.zeros(int(SR*.3), np.float32), noise(1.5, 30, 90, .1)])
        else:
            sig = np.concatenate([beeps(k+1), np.zeros(int(SR*.3), np.float32), noise(1.2, 250, 6000, .1)])
        seg = np.zeros((len(sig)+int(SR*.8), count), np.float32); seg[:len(sig), k] = sig
        if roles[k] == 'PHANTOM_C':
            seg[:, :] = 0; seg[:len(sig), 0] = sig*.7071; seg[:len(sig), 1] = sig*.7071
        segs.append(seg)
    x = np.concatenate([np.zeros((SR//2, count), np.float32)] + segs)
    sf.write(path, x, SR, subtype='PCM_16', format='FLAC'); print(path, x.shape, f"{len(x)/SR:.1f}s")
out = sys.argv[1]; os.makedirs(out, exist_ok=True)
make(6, ['FL','FR','FC','LFE','BL','BR'], f'{out}/channel-test-5.1.flac')
make(8, ['FL','FR','FC','LFE','BL','BR','SL','SR'], f'{out}/channel-test-7.1.flac')
make(3, ['L','R','PHANTOM_C'], '/tmp/st3.flac')
x, _ = sf.read('/tmp/st3.flac', dtype='float32'); sf.write(f'{out}/channel-test-stereo.flac', x[:, :2], SR, subtype='PCM_16', format='FLAC'); print('stereo', x.shape)
