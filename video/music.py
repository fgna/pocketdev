"""Own quiet music, a soft click for every tap, and the voice on top. No foreign sound."""
import json,numpy as np,soundfile as sf
from scipy.signal import butter,lfilter,resample_poly
v,sr=sf.read('audio/voice.wav'); v=resample_poly(v,2,1); sr=48000; n=len(v); t=np.arange(n)/sr
f=lambda m:440*2**((m-69)/12); rng=np.random.default_rng(3)
chords=[[45,57,60,64,71],[41,53,60,64,69],[48,55,60,64,67],[43,55,59,62,69]]; bar=4.0
L=np.zeros(n);R=np.zeros(n)
for i in range(int(n/sr/bar)+1):
    a=int(i*bar*sr); e=min(n,a+int((bar+1.6)*sr)); x=np.arange(e-a)/sr
    if e<=a: break
    env=np.minimum(1,x/1.1)*np.clip((bar+1.6-x)/1.6,0,1)
    for j,m in enumerate(chords[i%4]):
        for d,ch in((-.12,L),(.12,R)): ch[a:e]+=env*(np.sin(2*np.pi*(f(m)+d)*x)+.25*np.sin(4*np.pi*(f(m)-d)*x))*(.5 if j else .8)*.09
    for s in range(8): # a light plucked figure
        m=chords[i%4][1+[0,2,1,3,2,3,1,2][s]]+12; b=a+int(s*bar/8*sr); q=min(n,b+int(1.2*sr))
        if q>b:
            y=np.arange(q-b)/sr; w=np.sin(2*np.pi*f(m)*y)*np.exp(-y*5)*np.minimum(1,y/.004)*.06; L[b:q]+=w*(.6+.4*(s%2)); R[b:q]+=w*(1-.4*(s%2))
b,a=butter(2,3200/(sr/2)); L=lfilter(b,a,L);R=lfilter(b,a,R)
loud=np.sqrt(lfilter(*butter(1,3/(sr/2)),v*v).clip(0)); duck=1/(1+9*loud)
fade=np.clip(t/1.5,0,1)*np.clip((n/sr-t)/2.5,0,1)
M=np.stack([L,R],1)*(duck*fade)[:,None]*.75
for at in json.load(open('audio/taps.json')):
    b=int((at+.2)*sr); y=np.arange(int(.05*sr))/sr; M[b:b+len(y)]+=(np.sin(2*np.pi*1500*y)*np.exp(-y*110)*.13)[:,None]
sf.write('audio/mix.wav',np.clip(M+v[:,None]*1.0,-1,1),sr); print('voice',20*np.log10(np.sqrt((v**2).mean())),'music',20*np.log10(np.sqrt((M**2).mean())))
