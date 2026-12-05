import sounddevice as sd, numpy as np, sys, time
dur=float(sys.argv[1]); dev=int(sys.argv[2])
with sd.OutputStream(device=dev, channels=2, samplerate=int(sd.query_devices(dev)['default_samplerate']), dtype='float32') as s:
    end=time.time()+dur; z=np.zeros((4800,2),np.float32)
    while time.time()<end: s.write(z)
