import sounddevice as sd, numpy as np, sys, time
dur=float(sys.argv[1]); name=sys.argv[2].upper()
sd._terminate(); sd._initialize()
dev=[i for i,d in enumerate(sd.query_devices()) if name in d['name'].upper() and d['max_output_channels']>0 and 'WASAPI' in sd.query_hostapis(d['hostapi'])['name']][0]
print("device", dev, sd.query_devices(dev)['name'], flush=True)
with sd.OutputStream(device=dev, channels=2, samplerate=int(sd.query_devices(dev)['default_samplerate']), dtype='float32') as s:
    end=time.time()+dur; z=np.zeros((4800,2),np.float32)
    while time.time()<end: s.write(z)
